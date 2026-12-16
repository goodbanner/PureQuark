(() => {
  'use strict';
  const meta = self.__PQ_STORE_META;
  if (self !== top || location.origin !== 'https://microsoftedge.microsoft.com' ||
      !/^\/addons(?:\/|$)/.test(location.pathname) || meta?.store !== 'edge' || !meta.edgeCompatibility) return;
  const version = meta.version;
  if (typeof version !== 'string' || !/^\d+(?:\.\d+){3}$/.test(version)) return;
  const original = navigator.userAgentData;
  const desktop = !/Android|Mobile|iPhone|iPad/i.test(navigator.userAgent) && /\bChrome\//.test(navigator.userAgent);
  const platform = desktop ? (/Windows/i.test(navigator.userAgent) ? 'Windows' : /Macintosh/i.test(navigator.userAgent) ? 'macOS' : 'Linux') :
    original?.platform || (/Android/i.test(navigator.userAgent) ? 'Android' : '');
  const major = version.split('.')[0];
  const originalBrands = original?.brands || [{ brand: 'Chromium', version: major }];
  const brands = Object.freeze([...originalBrands.filter(item => item.brand !== 'Microsoft Edge').map(item => Object.freeze({ ...item })),
    Object.freeze({ brand: 'Microsoft Edge', version: major })]);
  const data = {
    brands, mobile: desktop ? false : original?.mobile ?? /Android|Mobile/i.test(navigator.userAgent), platform,
    toJSON() { return { brands: brands.map(item => ({ ...item })), mobile: this.mobile, platform: this.platform }; },
    async getHighEntropyValues(hints) {
      if (!Array.isArray(hints) || hints.some(value => typeof value !== 'string')) throw new TypeError('Invalid entropy hints');
      const value = original?.getHighEntropyValues ? await original.getHighEntropyValues(hints) : {};
      const result = { ...value, brands: brands.map(item => ({ ...item })), mobile: this.mobile, platform: this.platform };
      if (desktop) {
        if (hints.includes('model')) result.model = '';
        if (hints.includes('platformVersion')) result.platformVersion = '';
      }
      if (hints.includes('uaFullVersion')) result.uaFullVersion = version;
      if (hints.includes('fullVersionList')) result.fullVersionList = [...(value.fullVersionList || []).filter(item => item.brand !== 'Microsoft Edge'), { brand: 'Microsoft Edge', version }];
      return result;
    }
  };
  try { Object.defineProperty(navigator, 'userAgentData', { configurable: true, value: Object.freeze(data) }); } catch (_) { /* Native may supply a fixed UA-CH object. */ }
  if (!/\bEdg\//.test(navigator.userAgent)) {
    try { Object.defineProperty(navigator, 'userAgent', { configurable: true, value: navigator.userAgent + ' Edg/' + version }); } catch (_) { /* Keep the real native UA when non-configurable. */ }
  }
})();
