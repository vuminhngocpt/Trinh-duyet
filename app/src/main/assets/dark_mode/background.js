let port = null;
let enabled = true;

function loadSavedState() {
  if (!browser.storage?.local) return;
  browser.storage.local.get("darkModeEnabled")
    .then((res) => {
      if (typeof res?.darkModeEnabled === "boolean") {
        enabled = res.darkModeEnabled;
      }
    })
    .catch(() => {});
}

function saveState(value) {
  enabled = value;
  if (!browser.storage?.local) return;
  browser.storage.local.set({ darkModeEnabled: value }).catch(() => {});
}

function broadcast() {
  browser.tabs.query({})
    .then((tabs) => {
      for (const tab of tabs) {
        if (tab.id != null) {
          browser.tabs.sendMessage(tab.id, { type: "DARK_MODE", enabled }).catch(() => {});
        }
      }
    })
    .catch(() => {});
}

function connectNative() {
  try {
    port = browser.runtime.connectNative("lite_dark_mode");

    port.onMessage.addListener((msg) => {
      if (msg && typeof msg.enabled === "boolean") {
        saveState(msg.enabled);
        broadcast();
      }
    });

    port.onDisconnect.addListener(() => {
      port = null;
      setTimeout(connectNative, 1500);
    });
  } catch (_) {
    setTimeout(connectNative, 2000);
  }
}

browser.runtime.onMessage.addListener((msg) => {
  if (msg && msg.type === "GET_DARK_MODE") {
    if (browser.storage?.local) {
      return browser.storage.local.get("darkModeEnabled")
        .then((res) => ({
          enabled: typeof res?.darkModeEnabled === "boolean" ? res.darkModeEnabled : enabled
        }))
        .catch(() => ({ enabled }));
    }
    return Promise.resolve({ enabled });
  }
});

loadSavedState();
connectNative();
