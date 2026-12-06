package com.purequark.app.feature.popup

import com.purequark.app.config.ModuleSettings
import org.json.JSONObject

/**
 * Verified against vendors~real-index.61f71249fec8f79c824a.js (SHA-256 8205c072...9dd1e).
 * Factory 370 owns the modal queue. Its source fingerprint is checked before wrapping.
 * The wrapper runs after that factory initializes, before its callers receive exports.
 * A changed frontend is left alone and reported through the existing browser console.
 */
internal object PopupWebScript {
    const val MARKER = "__purequarkPopupV2"

    fun create(settings: ModuleSettings.Snapshot): String {
        val options = JSONObject()
            .put("upgrade", settings.blocks(PopupRules.Rule.MEMBER_UPGRADE))
            .put("returnGift", settings.blocks(PopupRules.Rule.MEMBER_RETURN_GIFT))
            .put("retain", settings.blocks(PopupRules.Rule.MEMBER_COUPON_RETAIN))
            .put("diagnostics", settings.popupDiagnostics)
        return SOURCE.replace("__OPTIONS__", options.toString())
    }

    private val SOURCE = """
        ;(function () {
          'use strict';
          try {
            var page = new URL(location.href);
            if (window.top !== window || page.origin !== 'https://b.quark.cn' ||
                page.pathname !== '/apps/quark_cloudcheckoutsvipplus/routes/qkvipfull') return;
            if (window.__purequarkPopupV2) return;
            var options = __OPTIONS__;
            if (!options.upgrade && !options.returnGift && !options.retain) return;
            var seen = Object.create(null), reports = 0;
            function report(event) {
              if (!options.diagnostics || reports >= 20 || seen[event]) return;
              seen[event] = true; reports++;
              if (window.console && console.info) console.info('[PureQuark] ' + event);
            }
            function hash(text) {
              var value = 2166136261;
              for (var i = 0; i < text.length; i++) value = Math.imul(value ^ text.charCodeAt(i), 16777619);
              return value >>> 0;
            }
            function blocked(name, args) {
              if (name === 'BaBaUpdate') return options.upgrade;
              // Screenshot 4 is the old-user variant; new-user and ordinary coupons remain separate.
              if (name === 'FcRedEnvelope') return options.returnGift &&
                (args.m_type === undefined || args.m_type === 'old');
              // Screenshot 5 uses invalid; do not hide coupon upgrades or first-arrival collection UI.
              if (name === 'RedEnvelopeIsAboutToExpire') return options.retain &&
                (args.m_type === undefined || args.m_type === 'invalid');
              return false;
            }
            function decorate(factory) {
              if (typeof factory !== 'function' || factory.__purequarkWrapped) return factory;
              var source = Function.prototype.toString.call(factory);
              if (source.length !== 4450 || hash(source) !== 3236232683) {
                report('POPUP_WEB_UNSUPPORTED factory=370');
                return factory;
              }
              function wrapped(module, exports, require) {
                factory.apply(this, arguments);
                var api = module.exports;
                if (!api || typeof api.showModal !== 'function' || typeof api.closeModal !== 'function') {
                  report('POPUP_WEB_UNSUPPORTED exports=370'); return;
                }
                var original = api.showModal;
                api.showModal = function (name, args) {
                  var input = args || {};
                  if (!blocked(name, input)) return original.apply(this, arguments);
                  // Decline before enqueue/render. Do not simulate purchase, coupon receipt,
                  // or mutate the selected product. Exit promotions must still leave the page.
                  if (input.stem === 'exit' && typeof input.onClose !== 'function') {
                    report('POPUP_WEB_SKIPPED missing_exit_callback');
                    return original.apply(this, arguments);
                  }
                  report('POPUP_WEB_BLOCKED name=' + name);
                  if (typeof input.onClose === 'function') input.onClose('iconClose');
                };
                window.__purequarkPopupV2.installed = true;
                report('POPUP_WEB_READY factory=370');
              }
              wrapped.__purequarkWrapped = true;
              return wrapped;
            }
            function prepare(chunk) {
              if (!Array.isArray(chunk) || !chunk[1] || typeof chunk[1][370] !== 'function') return;
              chunk[1][370] = decorate(chunk[1][370]);
            }
            var queue = window.webpackJsonp || [];
            if (!Array.isArray(queue)) return;
            // Each wrapper closes over its own predecessor. Webpack saves the old push
            // before replacing it, so a mutable shared delegate would recurse forever.
            function wrapPush(next) {
              return function () {
                for (var i = 0; i < arguments.length; i++) {
                  try { prepare(arguments[i]); } catch (_) { report('POPUP_WEB_SKIPPED chunk'); }
                }
                return next.apply(this, arguments);
              };
            }
            var currentPush = wrapPush(queue.push);
            Object.defineProperty(queue, 'push', {
              configurable: true,
              get: function () { return currentPush; },
              set: function (next) { if (typeof next === 'function') currentPush = wrapPush(next); }
            });
            for (var i = 0; i < queue.length; i++) prepare(queue[i]);
            window.webpackJsonp = queue;
            window.__purequarkPopupV2 = { installed: false };
            report('POPUP_WEB_ARMED');
          } catch (_) {}
        })();
    """.trimIndent()
}
