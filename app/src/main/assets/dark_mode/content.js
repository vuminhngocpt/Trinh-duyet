(() => {
  const STYLE_ID = "lite-dark-mode-style";
  const ATTR = "data-lite-dark";

  const CSS = `
    html[${ATTR}="1"] {
      color-scheme: dark !important;
      background-color: #121212 !important;
    }

    html[${ATTR}="1"] body {
      background-color: #121212 !important;
      color: #e8eaed !important;
    }

    html[${ATTR}="1"] :is(
      main, article, section, aside, header, footer, nav,
      table, thead, tbody, tr, td, th, dialog, blockquote,
      [role="dialog"], [class*="modal"], [class*="popup"],
      [class*="drawer"], [class*="menu"], [class*="dropdown"],
      [class*="card"], [class*="sheet"], [class*="box"],
      [class*="quote"], [class*="callout"], [class*="note"],
      [class*="info"], [class*="summary"], [class*="sapo"]
    ) {
      background-color: #1b1d20 !important;
      background-image: none !important;
      color: #e8eaed !important;
      border-color: #30343a !important;
    }

    /* Đảm bảo inline background sáng trên div/section cũng bị ép tối */
    html[${ATTR}="1"] :is(div, section, article, aside, td, th)[style*="background"] {
      background-color: #1b1d20 !important;
      background-image: none !important;
    }

    html[${ATTR}="1"] :is(
      h1, h2, h3, h4, h5, h6, p, li, dt, dd, label, legend,
      blockquote, blockquote *
    ) {
      color: #e8eaed !important;
    }

    html[${ATTR}="1"] a,
    html[${ATTR}="1"] a * {
      color: #8ab4f8 !important;
    }

    html[${ATTR}="1"] :is(input, textarea, select, button) {
      background-color: #1f2226 !important;
      color: #e8eaed !important;
      border-color: #3c4043 !important;
    }

    html[${ATTR}="1"] :is(img, video, canvas, svg, picture, iframe, [data-lite-ignore]) {
      filter: none !important;
    }
  `;

  function restoreDefaultLight() {
    document.querySelectorAll(`style#${STYLE_ID}`).forEach((el) => el.remove());

    const root = document.documentElement;
    if (root) {
      root.removeAttribute(ATTR);
      root.style.removeProperty("color-scheme");
      root.style.removeProperty("background");
      root.style.removeProperty("background-color");
      root.style.removeProperty("color");
    }

    const body = document.body;
    if (body) {
      body.style.removeProperty("color-scheme");
      body.style.removeProperty("background");
      body.style.removeProperty("background-color");
      body.style.removeProperty("color");
    }
  }

  function applyStyle(enabled) {
    const root = document.documentElement;
    if (!root) return;

    if (!enabled) {
      restoreDefaultLight();
      return;
    }

    root.setAttribute(ATTR, "1");
    let el = document.getElementById(STYLE_ID);
    if (!el) {
      el = document.createElement("style");
      el.id = STYLE_ID;
      el.textContent = CSS;
    }
    const target = document.head || root;
    if (target && el.parentNode !== target) {
      target.appendChild(el);
    }
  }

  function syncFromNative() {
    if (typeof browser === "undefined" || !browser.runtime?.sendMessage) {
      restoreDefaultLight();
      return;
    }
    browser.runtime
      .sendMessage({ type: "GET_DARK_MODE" })
      .then((res) => applyStyle(Boolean(res && res.enabled === true)))
      .catch(() => restoreDefaultLight());
  }

  syncFromNative();

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", syncFromNative, { once: true });
  }

  if (typeof browser !== "undefined" && browser.runtime?.onMessage) {
    browser.runtime.onMessage.addListener((msg) => {
      if (msg && msg.type === "DARK_MODE") {
        applyStyle(Boolean(msg.enabled));
      }
    });
  }
})();
