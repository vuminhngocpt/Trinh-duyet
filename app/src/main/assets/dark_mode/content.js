(() => {
  const STYLE_ID = "lite-dark-mode-style";
  const CSS = `
    :root, html, body {
      background-color: #121212 !important;
      color: #e8eaed !important;
      color-scheme: dark !important;
    }

    body * {
      background-color: transparent !important;
      border-color: #2c2f33 !important;
    }

    html body,
    html body div,
    html body section,
    html body article,
    html body main,
    html body aside,
    html body header,
    html body footer,
    html body nav,
    html body ul,
    html body li,
    html body table,
    html body tr,
    html body td,
    html body th,
    html body dialog,
    html body [class*="popup"],
    html body [class*="modal"],
    html body [class*="card"],
    html body [class*="box"],
    html body [class*="menu"],
    html body [class*="dropdown"] {
      background-color: #121212 !important;
      color: #e8eaed !important;
    }

    h1, h2, h3, h4, h5, h6, p, span, label, li, td, th, dt, dd {
      color: #e8eaed !important;
    }

    a, a * {
      color: #8ab4f8 !important;
    }

    input, textarea, select, button {
      background-color: #1f1f1f !important;
      color: #e8eaed !important;
      border-color: #3c4043 !important;
    }

    img, video, canvas, svg, picture, iframe {
      background-color: transparent !important;
      filter: none !important;
    }
  `;

  function applyStyle(enabled) {
    let el = document.getElementById(STYLE_ID);
    if (enabled) {
      if (!el) {
        el = document.createElement("style");
        el.id = STYLE_ID;
        el.textContent = CSS;
      }
      const target = document.head || document.documentElement;
      if (target && el.parentNode !== target) {
        target.appendChild(el);
      }
    } else if (el) {
      el.remove();
    }
  }

  function syncFromNative() {
    browser.runtime.sendMessage({ type: "GET_DARK_MODE" })
      .then((res) => applyStyle(Boolean(res && res.enabled)))
      .catch(() => applyStyle(true));
  }

  syncFromNative();

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", syncFromNative, { once: true });
  }

  browser.runtime.onMessage.addListener((msg) => {
    if (msg && msg.type === "DARK_MODE") {
      applyStyle(Boolean(msg.enabled));
    }
  });
})();
