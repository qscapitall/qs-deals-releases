(() => {
  // Background play: YouTube always sees the page as visible.
  try {
    const d = document.wrappedJSObject;
    Object.defineProperty(d, "hidden", { get: exportFunction(() => false, window), configurable: true });
    Object.defineProperty(d, "visibilityState", { get: exportFunction(() => "visible", window), configurable: true });
  } catch (e) {}
  const stop = e => e.stopImmediatePropagation();
  window.addEventListener("visibilitychange", stop, true);
  document.addEventListener("visibilitychange", stop, true);

  // Fallback ad skipper (uBlock Origin handles most ads before they load).
  const SKIP = ".ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button," +
               ".ytp-ad-skip-button-container button,button[id^='skip-button'],button[class*='skip-ad']";
  let adMode = false;
  setInterval(() => {
    document.querySelectorAll(SKIP).forEach(b => { try { b.click(); } catch (e) {} });
    const ad = document.querySelector(".ad-showing, .ad-interrupting");
    const v = (ad && ad.querySelector("video")) || document.querySelector("video");
    if (ad && v) {
      adMode = true;
      v.muted = true;
      try { v.playbackRate = 16; } catch (e) {}
      if (isFinite(v.duration) && v.duration > 0) v.currentTime = v.duration;
    } else if (adMode && v) {
      adMode = false;
      v.muted = false;
      v.playbackRate = 1;
    }
  }, 250);
})();
