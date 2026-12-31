(() => {
  const STYLE_ID = "lite-browser-force-dark";
  const CSS = `
    html.lite-force-dark {
      filter: invert(0.92) hue-rotate(180deg) !important;
      background: #121212 !important;
    }
    html.lite-force-dark img,
    html.lite-force-dark video,
    html.lite-force-dark canvas,
    html.lite-force-dark picture,
    html.lite-force-dark iframe,
    html.lite-force-dark [style*="background-image"] {
      filter: invert(1) hue-rotate(180deg) !important;
    }
  `;

  function applyState(enabled) {
    let style = document.getElementById(STYLE_ID);
    if (enabled) {
      if (!style) {
        style = document.createElement("style");
        style.id = STYLE_ID;
        style.textContent = CSS;
        (document.head || document.documentElement).appendChild(style);
      }
      document.documentElement.classList.add("lite-force-dark");
    } else {
      document.documentElement.classList.remove("lite-force-dark");
      if (style) style.remove();
    }
  }

  browser.runtime.onMessage.addListener((msg) => {
    if (msg && msg.type === "SET_DARK_MODE") {
      applyState(Boolean(msg.enabled));
    }
  });

  const port = browser.runtime.connectNative("lite_dark_mode");
  port.onMessage.addListener((msg) => {
    if (msg && typeof msg.enabled === "boolean") {
      applyState(msg.enabled);
    }
  });
})();
