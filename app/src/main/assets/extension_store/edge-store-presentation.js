(() => {
  'use strict';
  const meta = self.__PQ_STORE_META;
  if (self !== top || location.origin !== 'https://microsoftedge.microsoft.com' ||
      !/^\/addons(?:\/|$)/.test(location.pathname) || meta?.store !== 'edge') return;
  function apply() {
    if (!document.head) return;
    let viewport = document.querySelector('meta[name="viewport"]');
    if (!viewport) {
      viewport = document.createElement('meta');
      viewport.name = 'viewport';
      document.head.appendChild(viewport);
    }
    if (viewport.content !== 'width=device-width, initial-scale=1') viewport.content = 'width=device-width, initial-scale=1';
    if (!document.getElementById('pq-edge-store-mobile-layout')) {
      const style = document.createElement('style');
      style.id = 'pq-edge-store-mobile-layout';
      style.textContent = self.__PQ_EDGE_STORE_MOBILE_CSS;
      document.head.appendChild(style);
    }
  }
  const start = () => {
    apply();
    new MutationObserver(apply).observe(document.documentElement, { childList: true, subtree: true });
  };
  if (document.documentElement) start(); else addEventListener('DOMContentLoaded', start, { once: true });
})();
