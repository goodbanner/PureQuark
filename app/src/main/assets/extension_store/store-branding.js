/* Reword only store action controls; never hide permissions, warnings or dialogs. */
(() => {
  'use strict';
  const meta = self.__PQ_STORE_META;
  if (self !== top || !meta || location.origin !== (meta.store === 'chrome' ? 'https://chromewebstore.google.com' : 'https://microsoftedge.microsoft.com')) return;
  const controls = 'button,[role="button"]';
  const action = /(?:add\s+to|remove\s+from|install\s+(?:in|on|to)|添加(?:到|至)|从.*(?:移除|删除)|加(?:入|到)|hinzufügen|entfernen|ajouter|supprimer|añadir|quitar|adicionar|remover|aggiungi|rimuovi|追加|削除|추가|삭제)/i;
  const browserName = /(?:Google\s+Chrome|Microsoft\s+Edge|Chrome|Edge)/g;
  function rename(value) { return typeof value === 'string' && action.test(value) ? value.replace(browserName, 'Quark') : value; }
  function apply() {
    for (const control of document.querySelectorAll(controls)) {
      // Dialog copy and permission consent remain fully owned by the store/native UI.
      if (control.closest('dialog,[role="dialog"],[role="alertdialog"]')) continue;
      for (const target of [control, ...control.querySelectorAll('[aria-label],[title]')]) {
        for (const attribute of ['aria-label', 'title']) {
          const before = target.getAttribute(attribute), after = rename(before);
          if (before !== after) target.setAttribute(attribute, after);
        }
      }
      if (!action.test(control.textContent || '') || !(control.textContent || '').match(browserName)) continue;
      const walker = document.createTreeWalker(control, NodeFilter.SHOW_TEXT);
      for (let node = walker.nextNode(); node; node = walker.nextNode()) {
        if (node.parentElement?.closest('svg,script,style')) continue;
        node.nodeValue = node.nodeValue.replace(browserName, 'Quark');
      }
    }
  }
  let scheduled = false;
  const schedule = () => {
    if (scheduled) return;
    scheduled = true;
    (self.requestAnimationFrame || (callback => setTimeout(callback, 0)))(() => { scheduled = false; apply(); });
  };
  const start = () => {
    const root = document.documentElement;
    if (!root) return;
    apply();
    new MutationObserver(schedule).observe(root, { subtree: true, childList: true, characterData: true,
      attributes: true, attributeFilter: ['aria-label', 'title'] });
  };
  if (document.documentElement) start(); else addEventListener('DOMContentLoaded', start, { once: true });
})();
