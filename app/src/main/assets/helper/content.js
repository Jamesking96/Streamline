// Streamline helper - runs on YouTube pages.
// 1. Keeps the page "visible" so YouTube doesn't pause the video when the app is in the
//    pop-out window (YouTube pauses hidden pages to stop background play).
// 2. Opens a channel to the app so the app can ask for things the page normally only does on a tap:
//    - enterFullscreen: rotate-to-fullscreen
//    - pipEnter / pipExit: show only the video, filling the pop-out window
// 3. Tells the app the video's size so the pop-out window matches its shape.

// ---- 1. Always visible ----
(function keepPageVisible() {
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
  });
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
