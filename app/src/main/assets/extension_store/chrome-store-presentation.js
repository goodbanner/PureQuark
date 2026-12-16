/* CWS presentation is independent of installation, consent and package verification. */
(() => {
  'use strict';
  const meta = self.__PQ_STORE_META;
  if (self !== top || location.origin !== 'https://chromewebstore.google.com' || meta?.store !== 'chrome') return;

  // /unsupported is a separate server route, not an empty discover feed. The next
  // real navigation goes through the host's scoped HTTP UA policy again.
  if (location.pathname === '/unsupported' || location.pathname === '/unsupported/') {
    const home = new URL('/', location.href);
    home.search = location.search;
    // Do not create a redirect loop if the host did not apply its HTTP policy.
    try {
      const key = 'pq-store-home-recovery';
      const last = Number(sessionStorage.getItem(key) || 0);
      if (Date.now() - last < 30000) return;
      sessionStorage.setItem(key, String(Date.now()));
      location.replace(home.href);
    } catch (_) { /* Keep the real unsupported page when storage is unavailable. */ }
    return;
  }
  // Vivaldi's rebrand injection removes the standalone "Install Chrome"
  // promotion before renaming actions. Keep extension buttons and consent alone.
  function removeBrowserPromotions() {
    for (const button of document.querySelectorAll('button,a[role="button"]')) {
      const text = button.textContent || '';
      if (!text.includes('Chrome') || button.closest('dialog,[role="dialog"],[role="alertdialog"]') ||
          /(?:add\s+to|remove\s+from|添加|移除|删除)/i.test(text)) continue;
      let container = button;
      for (let depth = 0; depth < 5; depth++) {
        const parent = container.parentElement;
        if (!parent || parent === document.body || (parent.textContent || '').length > 300 ||
            parent.querySelectorAll('button,a[role="button"],a[href]').length > 1) break;
        container = parent;
      }
      if ((container.textContent || '').length - text.length < 20) continue;
      if (container.style.display !== 'none') container.style.display = 'none';
    }
  }
  function installLayout() {
    if (!document.head) return;
    let viewport = document.querySelector('meta[name="viewport"]');
    if (!viewport) {
      viewport = document.createElement('meta');
      viewport.name = 'viewport';
      document.head.appendChild(viewport);
    }
    if (viewport.content !== 'width=device-width, initial-scale=1') viewport.content = 'width=device-width, initial-scale=1';
    if (!document.getElementById('pq-chrome-store-mobile-layout')) {
      const style = document.createElement('style');
      style.id = 'pq-chrome-store-mobile-layout';
      style.textContent = self.__PQ_STORE_MOBILE_CSS;
      document.head.appendChild(style);
    }
    removeBrowserPromotions();
  }
  installLayout();
  // The store may replace its head during initial parsing or SPA transitions.
  const observer = new MutationObserver(installLayout);
  const start = () => { installLayout(); observer.observe(document.documentElement, { childList: true, subtree: true }); };
  if (document.documentElement) start(); else addEventListener('DOMContentLoaded', start, { once: true });
})();
