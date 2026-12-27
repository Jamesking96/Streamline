// Streamline helper - runs on YouTube pages.
// 1. Keeps the page "visible" so YouTube doesn't pause the video when the app is in the
//    pop-out window (YouTube pauses hidden pages to stop background play).
// 2. Opens a channel to the app so the app can ask for things the page normally only does on a tap:
//    - enterFullscreen: rotate-to-fullscreen
//    - pipEnter / pipExit: show only the video, filling the pop-out window
// 3. Tells the app the video's size so the pop-out window matches its shape.

// ---- 1. Always visible ----
(function keepPageVisible() {
  // Only the phone needs this (for the pop-out window). On a TV, YouTube must know when the app is
  // off the screen, or it carries on (autoplaying the next video) behind the TV's home screen.
  if (location.pathname.startsWith("/tv")) return;
  try {
    const page = document.wrappedJSObject;
    const define = (name, value) =>
      Object.defineProperty(page, name, {
        get: exportFunction(() => value, window),
        configurable: true,
      });
    define("hidden", false);
    define("webkitHidden", false);
    define("visibilityState", "visible");
    define("webkitVisibilityState", "visible");
    // YouTube pauses non-Premium videos when it learns the video went picture-in-picture.
    // Say PiP isn't available so it never sets that up.
    define("pictureInPictureEnabled", false);

    // YouTube also spots a pop-out by the window being much smaller than the screen
    // (outerWidth x outerHeight vs screen size) and pauses. Report the window as screen-sized.
    const win = window.wrappedJSObject;
    Object.defineProperty(win, "outerWidth", {
      get: exportFunction(() => window.screen.width, window), configurable: true,
    });
    Object.defineProperty(win, "outerHeight", {
      get: exportFunction(() => window.screen.height, window), configurable: true,
    });
  } catch (e) {
    console.warn("Streamline: couldn't override page visibility", e);
  }
  // Content-script listeners registered at document_start run before the page's own,
  // so stopping the event here means YouTube never hears that the page was hidden,
  // or that the video went into (or out of) the pop-out window.
  const swallow = (e) => e.stopImmediatePropagation();
  for (const type of ["visibilitychange", "webkitvisibilitychange",
                      "enterpictureinpicture", "leavepictureinpicture"]) {
    window.addEventListener(type, swallow, true);
    document.addEventListener(type, swallow, true);
  }
})();

// ---- Ads in YouTube's TV interface ----
// uBlock Origin's lists don't cover youtube.com/tv: its home page has a "Sponsored" banner that
// plays a video, and ad tiles mixed into the rows. They arrive as "adSlotRenderer" items in the
// page's data, so they're removed from that data before the page draws them (the same way uBO
// cleans the normal site), rather than hidden afterwards where the remote could still land on them.
(function removeTvAds() {
  // The phone site is covered by uBlock Origin; only the TV interface needs this
  if (!location.pathname.startsWith("/tv")) return;
  const AD_HINT = /adSlotRenderer|adPlacements|playerAds|adSlots/;
  const DROP_KEYS = ["adPlacements", "adSlots", "playerAds"];

  // How much time this costs, reported once to the app's log (to keep an eye on TV speed)
  const cost = { parses: 0, cleaned: 0, ms: 0, worst: 0 };
  setTimeout(() => {
    if (port) port.postMessage({ type: "log", text:
      `TV ad removal: ${cost.cleaned} of ${cost.parses} responses cleaned, ` +
      `${Math.round(cost.ms)} ms in total, slowest ${Math.round(cost.worst)} ms` });
  }, 45000);

  // Works on the page's own objects (not through the content script's safety wrapper)
  function prune(node, depth) {
    if (!node || typeof node !== "object" || depth > 40) return;
    if (Array.isArray(node)) {
      for (let i = node.length - 1; i >= 0; i--) {
        const v = node[i];
        if (v && typeof v === "object" && !Array.isArray(v) && "adSlotRenderer" in v) node.splice(i, 1);
        else prune(v, depth + 1);
      }
      return;
    }
    for (const k of DROP_KEYS) if (k in node) delete node[k];
    for (const k in node) prune(node[k], depth + 1);
  }

  function clean(result, text) {
    cost.parses++;
    try {
      if (typeof text === "string" && (text.length < 200 || !AD_HINT.test(text))) return;
      const t0 = performance.now();
      prune(XPCNativeWrapper.unwrap(result), 0);
      const ms = performance.now() - t0;
      cost.cleaned++;
      cost.ms += ms;
      cost.worst = Math.max(cost.worst, ms);
    } catch (e) { /* never break the page */ }
  }

  try {
    const pageJSON = window.wrappedJSObject.JSON;
    const origParse = pageJSON.parse;
    exportFunction(function (text, reviver) {
      const result = origParse.call(pageJSON, text, reviver);
      clean(result, text);
      return result;
    }, pageJSON, { defineAs: "parse" });

    const respProto = window.wrappedJSObject.Response.prototype;
    const origJson = respProto.json;
    exportFunction(function () {
      return origJson.call(this).then(exportFunction((data) => {
        clean(data, null);
        return data;
      }, window));
    }, respProto, { defineAs: "json" });
  } catch (e) {
    console.warn("Streamline: couldn't set up TV ad removal", e);
  }
})();

// ---- Remote speed (TV) ----
// Times each arrow press: until YouTube moves its highlight, and until that's on the screen.
// The app asks for the numbers with the "latency" action (development).
const remoteSpeed = (() => {
  const samples = [];
  let pressAt = 0;
  if (location.pathname.startsWith("/tv")) {
    window.addEventListener("keydown", (e) => {
      if (e.key.startsWith("Arrow")) pressAt = performance.now();
    }, true);
    document.addEventListener("focusin", () => {
      if (!pressAt) return;
      const t0 = pressAt, focused = performance.now();
      pressAt = 0;
      // Two animation frames later the change has been drawn; then count the frames drawn in the
      // next half second, while YouTube slides the row along (60 per second is smooth)
      requestAnimationFrame(() => requestAnimationFrame(() => {
        const drawn = performance.now();
        let frames = 0;
        const count = () => {
          frames++;
          if (performance.now() - drawn < 500) requestAnimationFrame(count);
          else {
            samples.push([focused - t0, drawn - t0, frames * 1000 / (performance.now() - drawn)]);
            if (samples.length > 200) samples.shift();
          }
        };
        requestAnimationFrame(count);
      }));
    }, true);
  }
  return {
    report() {
      if (!samples.length) return "remote speed: no presses timed yet";
      const avg = (i) => Math.round(samples.reduce((s, x) => s + x[i], 0) / samples.length);
      const worst = Math.round(Math.max(...samples.map((x) => x[1])));
      const text = `remote speed: ${samples.length} presses, highlight moved after ${avg(0)} ms, ` +
        `on screen after ${avg(1)} ms (slowest ${worst} ms), ${avg(2)} frames a second while moving`;
      samples.length = 0;
      return text;
    },
  };
})();

// ---- 2. Channel to the app ----
let port = null;
let retries = 0;

function connect() {
  try {
    port = browser.runtime.connectNative("ytbrowser");
  } catch (e) {
    scheduleReconnect();
    return;
  }
  port.onMessage.addListener((msg) => {
    if (!msg) return;
    if (msg.action === "enterFullscreen") enterFullscreen();
    else if (msg.action === "pipEnter") pipEnter();
    else if (msg.action === "pipExit") pipExit();
    else if (msg.action === "probe") probe();
    // TV Navigation Designer: the connections, and describing the open page
    else if (msg.action === "nav") {
      tvNav.setNav(msg.data);
      port.postMessage({ type: "log", text: "TV connections loaded: " +
        Object.keys((msg.data && msg.data.pages) || {}).length + " pages" });
    }
    else if (msg.action === "export") port.postMessage({ type: "export", data: tvNav.exportPage() });
    else if (msg.action === "debug") tvNav.setDebug(true);
    else if (msg.action === "latency") port.postMessage({ type: "log", text: remoteSpeed.report() });
  });
  tvNav.setPress((key) => { if (port) port.postMessage({ type: "press", key }); });
  tvNav.setLog((text) => { if (port) port.postMessage({ type: "log", text }); });
  port.onDisconnect.addListener(() => {
    port = null;
    scheduleReconnect();
  });
  const v = mainVideo();
  if (v) reportSize(v);
}

function scheduleReconnect() {
  if (retries++ < 10) setTimeout(connect, 1000);
}

/** The video that matters: the one playing, else the biggest. */
function mainVideo() {
  const videos = Array.from(document.querySelectorAll("video"));
  if (videos.length === 0) return null;
  const playing = videos.filter((v) => !v.paused && !v.ended);
  const pool = playing.length ? playing : videos;
  return pool.reduce((a, b) =>
    b.videoWidth * b.videoHeight > a.videoWidth * a.videoHeight ? b : a
  );
}

// ---- Rotate to full screen ----
function enterFullscreen() {
  if (document.fullscreenElement) return;
  if (!mainVideo()) return;
  // Prefer YouTube's own full screen button so its player switches to its full screen layout
  const button = document.querySelector(
    "button.fullscreen-icon, .ytp-fullscreen-button, button[aria-label*='ull screen']"
  );
  if (button) {
    button.click();
    setTimeout(() => { if (!document.fullscreenElement) fullscreenPlayer(); }, 400);
  } else {
    fullscreenPlayer();
  }
}

function fullscreenPlayer() {
  const el =
    document.querySelector("#player-container-id") ||
    document.querySelector(".html5-video-player") ||
    mainVideo();
  if (el && el.requestFullscreen) {
    el.requestFullscreen().catch((e) => console.warn("Streamline: fullscreen refused", e));
  }
}

// ---- Pop-out: show only the video ----
const PIP_CSS = `
html.streamline-pip, html.streamline-pip body {
  background: #000 !important; overflow: hidden !important;
}
html.streamline-pip body * { visibility: hidden !important; }
html.streamline-pip .streamline-pip-ancestor {
  transform: none !important; filter: none !important; perspective: none !important;
  contain: none !important; will-change: auto !important; overflow: visible !important;
}
html.streamline-pip video.streamline-pip-video {
  visibility: visible !important;
  position: fixed !important; top: 0 !important; left: 0 !important;
  width: 100vw !important; height: 100vh !important;
  max-width: none !important; max-height: none !important; margin: 0 !important;
  object-fit: contain !important; background: #000 !important;
  transform: none !important; z-index: 2147483647 !important;
}`;

function pipEnter() {
  const video = mainVideo();
  if (!video) return;
  if (!document.getElementById("streamline-pip-style")) {
    const style = document.createElement("style");
    style.id = "streamline-pip-style";
    style.textContent = PIP_CSS;
    (document.head || document.documentElement).appendChild(style);
  }
  video.classList.add("streamline-pip-video");
  // Ancestors with transforms etc. would trap a fixed-position child; neutralise them
  for (let a = video.parentElement; a && a !== document.documentElement; a = a.parentElement) {
    a.classList.add("streamline-pip-ancestor");
  }
  document.documentElement.classList.add("streamline-pip");
}

function pipExit() {
  document.documentElement.classList.remove("streamline-pip");
  for (const el of document.querySelectorAll(".streamline-pip-video, .streamline-pip-ancestor")) {
    el.classList.remove("streamline-pip-video", "streamline-pip-ancestor");
  }
}

// ---- Development: describe the page's structure ----
function describe(el) {
  if (!el) return "none";
  const r = el.getBoundingClientRect();
  const cls = (el.className && el.className.baseVal === undefined ? String(el.className) : "").split(" ").slice(0, 3).join(".");
  return `${el.tagName.toLowerCase()}${el.id ? "#" + el.id : ""}${cls ? "." + cls : ""} [${Math.round(r.x)},${Math.round(r.y)},${Math.round(r.width)},${Math.round(r.height)}]`;
}

function probe() {
  const lines = [];
  lines.push("url " + location.href + " viewport " + innerWidth + "x" + innerHeight);
  lines.push("active " + describe(document.activeElement));
  const walk = (el, depth) => {
    if (depth > 9 || lines.length > 160) return;
    for (const c of el.children) {
      const tag = c.tagName.toLowerCase();
      const r = c.getBoundingClientRect();
      if (tag.startsWith("ytlr-") && r.width > 0 && r.height > 0) {
        lines.push("  ".repeat(depth) + describe(c) + (c.getAttribute("tabindex") !== null ? " tabindex" : "") +
          (c === document.activeElement ? " ACTIVE" : ""));
      }
      walk(c, depth + (tag.startsWith("ytlr-") ? 1 : 0));
    }
  };
  walk(document.body, 0);
  if (port) port.postMessage({ type: "probe", text: lines.join("\n") });
}

// ---- 3. Video size for the pop-out shape ----
function reportSize(video) {
  if (port && video.videoWidth > 0 && video.videoHeight > 0) {
    port.postMessage({ type: "videoSize", width: video.videoWidth, height: video.videoHeight });
  }
}

for (const type of ["loadedmetadata", "resize", "playing"]) {
  // Media events don't bubble, but they can be caught on the way down
  document.addEventListener(type, (e) => {
    if (e.target && e.target.tagName === "VIDEO" && e.target === mainVideo()) reportSize(e.target);
  }, true);
}

connect();
