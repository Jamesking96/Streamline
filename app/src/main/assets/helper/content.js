// Runs on YouTube pages. Opens a channel to the app so the app can ask for things
// the page normally only does on a tap - currently: entering full screen when the phone is rotated.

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
    if (msg && msg.action === "enterFullscreen") enterFullscreen();
  });
  port.onDisconnect.addListener(() => {
    port = null;
    scheduleReconnect();
  });
}

function scheduleReconnect() {
  if (retries++ < 10) setTimeout(connect, 1000);
}

function enterFullscreen() {
  if (document.fullscreenElement) return;
  if (!document.querySelector("video")) return;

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
    document.querySelector("video");
  if (el && el.requestFullscreen) {
    el.requestFullscreen().catch((e) => console.warn("YT Browser: fullscreen refused", e));
  }
}

connect();
