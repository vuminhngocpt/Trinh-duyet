let darkModeEnabled = true;
let nativePort = null;

function broadcastToTabs() {
  browser.tabs.query({}).then((tabs) => {
    for (const tab of tabs) {
      if (tab.id != null) {
        browser.tabs.sendMessage(tab.id, {
          type: "SET_DARK_MODE",
          enabled: darkModeEnabled
        }).catch(() => {});
      }
    }
  }).catch(() => {});
}

browser.runtime.onConnectExternal.addListener((port) => {
  if (port.name !== "lite_dark_mode") return;
  nativePort = port;
  port.postMessage({ enabled: darkModeEnabled });
  port.onMessage.addListener((msg) => {
    if (msg && typeof msg.enabled === "boolean") {
      darkModeEnabled = msg.enabled;
      broadcastToTabs();
    }
  });
});

browser.runtime.onConnect.addListener((port) => {
  if (port.name !== "lite_dark_mode") return;
  port.postMessage({ enabled: darkModeEnabled });
});
