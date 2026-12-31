(() => {
  const STYLE_ID = "lite-dark-mode-style";
  const CSS = `
    html {
      background-color: #121212 !important;
      color-scheme: dark !important;
    }
    body {
      background-color: #121212 !important;
      color: #e8eaed !important;
    }
    div, section, article, main, aside, header, footer, nav, ul, li, table, tr, td, th, pre, code {
      background-color: transparent;
    }
    a {
      color: #8ab4f8 !important;
    }
    img, video, canvas, svg, picture, iframe {
      color-scheme: normal;
    }
  `;

  function applyStyle(enabled) {
    let el = document.getElementById(STYLE_ID);
    if (enabled) {
      if (!el) {
        el = document.createElement("style");
        el.id = STYLE_ID;
        el.textContent = CSS;
        (document.documentElement || document.head).appendChild(el);
      }
    } else if (el) {
      el.remove();
    }
  }

  browser.runtime.sendMessage({ type: "GET_DARK_MODE" })
    .then((res) => applyStyle(Boolean(res && res.enabled)))
    .catch(() => applyStyle(true));

  browser.runtime.onMessage.addListener((msg) => {
    if (msg && msg.type === "DARK_MODE") {
      applyStyle(Boolean(msg.enabled));
    }
  });
})();
