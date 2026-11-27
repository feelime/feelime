/**
 * 直出键盘（formatVersion 2）的共用键面组件。
 *
 * 同一个组件同时服务两处：
 *   - 正式 IME 键面（assets/keyboard/keyboard.js 挂载，动作交给原生提交）
 *   - 设置页 Agent 对话里的所见即所得试打框（动作交给内存文本框）
 *
 * 只消费 native 已验证的 rows；不解释 HTML、不加载包内资源、不执行任何
 * 模型提供的代码。手势结算只发生在这里，避免宿主再绑一套监听造成双发。
 *
 * 语法保持 Chrome 66 可解析（本项目旧 WebView 兼容带）。
 */
(function (global) {
    'use strict';

    var SWIPE_PX = 24;
    var HOLD_MS = 450;
    var LONG_PRESS_MOVE_PX = 12;

    function el(tag, cls) {
        var node = document.createElement(tag);
        if (cls) node.className = cls;
        return node;
    }

    function pointOf(touch) {
        return { x: touch.clientX, y: touch.clientY };
    }

    function mount(root, rows, options, sink) {
        var opts = options || {};
        var onRecord = typeof opts.onRecord === 'function' ? opts.onRecord : null;
        var holdMs = Number(opts.holdMs) > 0 ? Number(opts.holdMs) : HOLD_MS;

        var sessions = {}; // Touch.identifier → 按压会话（支持双指）
        var popup = null;
        var destroyed = false;
        // 直出 26 键的一键大写：shift 只在组件内结算，不发给原生。
        var shiftOnce = false;
        var shiftKeys = [];

        function syncShift() {
            shiftKeys.forEach(function (node) {
                node.classList.toggle('shift-on', shiftOnce);
            });
        }

        root.classList.add('d2-root');

        function record(key, gesture, choiceId, result) {
            if (!onRecord || !key) return;
            var effect = result && result.effect ? result.effect : null;
            onRecord({
                keyId: key.id,
                gesture: gesture,
                choiceId: choiceId || null,
                status: (result && result.status) || 'applied',
                effect: effect,
            });
        }

        function apply(key, gesture, action, choiceId) {
            if (action && action.type === 'edit' && action.name === 'shift') {
                shiftOnce = !shiftOnce;
                syncShift();
                record(key, gesture, choiceId, { status: 'applied' });
                return;
            }
            if (shiftOnce && gesture === 'tap' && key.up) {
                // 有上滑大写字面时，shift + 点按等价于上滑；一次性。
                action = key.up;
            }
            if (shiftOnce && gesture === 'tap') {
                shiftOnce = false;
                syncShift();
            }
            if (!action || action.type === 'none') {
                record(key, gesture, choiceId, { status: 'unbound' });
                return;
            }
            var result = sink(action, {
                keyId: key.id,
                gesture: gesture,
                choiceId: choiceId || null,
                key: key,
            }) || { status: 'applied' };
            record(key, gesture, choiceId, result);
        }

        function closePopup() {
            if (popup && popup.box && popup.box.parentNode) {
                popup.box.parentNode.removeChild(popup.box);
            }
            popup = null;
        }

        function dropSession(s, recordCancel) {
            if (!s) return;
            if (s.holdTimer) clearTimeout(s.holdTimer);
            s.holdTimer = null;
            if (s.keyEl) s.keyEl.classList.remove('active-touch');
            delete sessions[s.id];
            if (popup && popup.ownerId === s.id) closePopup();
            if (recordCancel && !s.consumed) {
                record(s.key, 'cancelled', null, { status: 'cancelled' });
            }
        }

        function cancelAll() {
            Object.keys(sessions).forEach(function (id) {
                dropSession(sessions[id], true);
            });
            closePopup();
        }

        /** 直出键在 touchend 里切层（符号/数字）：浏览器随后合成的
         *  click 会按新层重新命中同一坐标（例如符号层的「ABC」），把
         *  刚打开的层又切回去。吞掉紧随其后的这一次 click。 */
        function swallowNextClick() {
            var timer = 0;
            function cleanup() {
                document.removeEventListener('click', eat, true);
                clearTimeout(timer);
            }
            function eat(event) {
                event.preventDefault();
                event.stopPropagation();
                cleanup();
            }
            timer = setTimeout(cleanup, 500);
            document.addEventListener('click', eat, true);
        }

        function openPopup(key, keyEl, ownerId) {
            var rect = keyEl.getBoundingClientRect();
            var box = el('div', 'd2-popup');
            var maxWidth = Math.max(120, window.innerWidth - 4);
            box.style.maxWidth = maxWidth + 'px';
            // 固定定位 + 只给 left 时，shrink-to-fit 只拿「left 到右缘」
            // 的宽度，靠右的键会把弹层挤成单列、纵向溢出。先按内容
            // 宽度布局，再由上面的 maxWidth 折行。
            box.style.width = 'max-content';
            box.style.left = Math.max(2, rect.left) + 'px';
            box.style.top = Math.max(2, rect.top - 56) + 'px';
            box.style.minWidth = Math.max(rect.width, 120) + 'px';
            var items = key.hold.items;
            var nodes = [];
            items.forEach(function (item) {
                var btn = el('button', 'd2-popup-item');
                btn.type = 'button';
                btn.textContent = item.label;
                btn.dataset.choiceId = item.id;
                box.appendChild(btn);
                nodes.push(btn);
            });
            document.body.appendChild(box);
            popup = {
                box: box,
                nodes: nodes,
                key: key,
                index: -1,
                ownerId: ownerId,
            };
            // 换行后的实测尺寸决定落点：超宽回推左边，太高则整体上移
            // （窄屏上长标签会折成多行，固定 top-56 会把末尾候选推出
            // 键盘视口）。
            var boxRect = box.getBoundingClientRect();
            var left = Math.max(2, rect.left);
            if (left + boxRect.width > window.innerWidth - 2) {
                left = Math.max(2, window.innerWidth - boxRect.width - 2);
            }
            var top = Math.max(2, rect.top - 56);
            if (top + boxRect.height > window.innerHeight - 2) {
                top = Math.max(2, window.innerHeight - boxRect.height - 2);
            }
            box.style.left = left + 'px';
            box.style.top = top + 'px';
            return popup;
        }

        function selectPopupAt(x, y) {
            if (!popup) return;
            var rect = popup.box.getBoundingClientRect();
            var inside = x >= rect.left && x <= rect.right && y >= rect.top && y <= rect.bottom;
            if (!inside) {
                popup.index = -1;
                popup.nodes.forEach(function (node) {
                    node.classList.remove('selected');
                });
                return;
            }
            // 只认实际按钮矩形：换行后的行间空隙与框内留白不得命中候
            // 选项（抬手落在空隙里等于取消）。
            var hit = -1;
            popup.nodes.forEach(function (node, i) {
                var r = node.getBoundingClientRect();
                if (x >= r.left && x <= r.right && y >= r.top && y <= r.bottom) hit = i;
            });
            popup.index = hit;
            popup.nodes.forEach(function (node, i) {
                node.classList.toggle('selected', i === hit);
            });
        }

        function startSession(touch, keyEl) {
            var key = keysById[keyEl.dataset.keyId];
            if (!key) return;
            var start = pointOf(touch);
            var s = {
                id: touch.identifier,
                key: key,
                keyEl: keyEl,
                startX: start.x,
                startY: start.y,
                holdTimer: null,
                consumed: false,
                popupMode: false,
            };
            sessions[s.id] = s;
            keyEl.classList.add('active-touch');
            if (key.hold) {
                s.holdTimer = setTimeout(function () {
                    if (destroyed || sessions[s.id] !== s) return;
                    if (key.hold.type === 'choices') {
                        // 同一时刻只保留一个候选弹层；第二根手指的长按
                        // 直接作废，避免两个 owner 抢同一个 index。
                        if (popup) { s.consumed = true; s.keyEl.classList.remove('active-touch'); return; }
                        s.popupMode = true;
                        openPopup(key, keyEl, s.id);
                    } else {
                        s.consumed = true;
                        s.keyEl.classList.remove('active-touch');
                        apply(key, 'hold', key.hold, null);
                    }
                }, holdMs);
            }
        }

        function onTouchStart(event) {
            if (destroyed) return;
            var changed = event.changedTouches ? Array.prototype.slice.call(event.changedTouches) : [];
            changed.forEach(function (touch) {
                if (sessions[touch.identifier]) return;
                var el = touch.target || event.target;
                var keyEl = el && el.closest ? el.closest('.d2-key') : null;
                if (!keyEl) return;
                startSession(touch, keyEl);
            });
        }

        function onTouchMove(event) {
            var changed = event.changedTouches ? Array.prototype.slice.call(event.changedTouches) : [];
            changed.forEach(function (touch) {
                var s = sessions[touch.identifier];
                if (!s) return;
                var p = pointOf(touch);
                if (s.popupMode && popup && popup.ownerId === s.id) {
                    selectPopupAt(p.x, p.y);
                    return;
                }
                // 明确的上/下滑可以取消长按计时，避免手指已经离开键面后
                // 再弹候选。位移不足时保持长按。
                var dx = p.x - s.startX;
                var dy = p.y - s.startY;
                if (Math.abs(dy) > LONG_PRESS_MOVE_PX && Math.abs(dy) > Math.abs(dx) &&
                    s.holdTimer) {
                    clearTimeout(s.holdTimer);
                    s.holdTimer = null;
                }
            });
        }

        function onTouchEnd(event) {
            var changed = event.changedTouches ? Array.prototype.slice.call(event.changedTouches) : [];
            changed.forEach(function (touch) {
                var s = sessions[touch.identifier];
                if (!s) return;
                var p = pointOf(touch);
                if (s.holdTimer) clearTimeout(s.holdTimer);
                s.holdTimer = null;
                s.keyEl.classList.remove('active-touch');
                delete sessions[s.id];
                swallowNextClick();
                if (s.consumed) {
                    if (popup && popup.ownerId === s.id) closePopup();
                    return;
                }
                if (s.popupMode) {
                    // 用抬起位置再命中一次（不是上次 move 的残留 index）。
                    if (popup && popup.ownerId === s.id) selectPopupAt(p.x, p.y);
                    var chosen = popup && popup.ownerId === s.id && popup.index >= 0
                        ? popup.nodes[popup.index] : null;
                    if (popup && popup.ownerId === s.id) closePopup();
                    if (!chosen) {
                        record(s.key, 'hold', null, { status: 'cancelled' });
                        return;
                    }
                    var item = s.key.hold.items.filter(function (it) {
                        return it.id === chosen.dataset.choiceId;
                    })[0];
                    if (item) apply(s.key, 'hold', { type: 'text', text: item.text }, item.id);
                    else record(s.key, 'hold', null, { status: 'cancelled' });
                    return;
                }
                var dx = p.x - s.startX;
                var dy = p.y - s.startY;
                if (Math.abs(dy) >= SWIPE_PX && Math.abs(dy) >= Math.abs(dx)) {
                    var gesture = dy < 0 ? 'up' : 'down';
                    apply(s.key, gesture, s.key[gesture], null);
                    return;
                }
                apply(s.key, 'tap', s.key.tap, null);
            });
        }

        function onTouchCancel(event) {
            var changed = event && event.changedTouches
                ? Array.prototype.slice.call(event.changedTouches) : [];
            if (changed.length === 0) {
                cancelAll();
                return;
            }
            changed.forEach(function (touch) {
                dropSession(sessions[touch.identifier], true);
            });
        }

        function clearRoot() {
            while (root.firstChild) root.removeChild(root.firstChild);
        }

        var keysById = {};
        var rowsEl = [];
        clearRoot();

        (rows || []).forEach(function (row) {
            var rowEl = el('div', 'kb-row d2-row');
            (row.keys || []).forEach(function (key) {
                keysById[key.id] = key;
                var keyEl = el('button', 'kb-key kb-letter d2-key');
                keyEl.type = 'button';
                keyEl.dataset.keyId = key.id;
                keyEl.style.flexGrow = String(key.width || 1);
                if (key.altText) {
                    var alt = el('span', 'kb-alt d2-alt');
                    alt.textContent = key.altText;
                    keyEl.appendChild(alt);
                }
                var label = el('span', 'kb-main d2-label');
                label.textContent = key.label;
                keyEl.appendChild(label);
                if (key.tap && key.tap.type === 'edit' && key.tap.name === 'shift') {
                    keyEl.classList.add('d2-shift');
                    shiftKeys.push(keyEl);
                }
                rowEl.appendChild(keyEl);
            });
            rowsEl.push(rowEl);
            root.appendChild(rowEl);
        });

        root.addEventListener('touchstart', onTouchStart, { passive: true });
        window.addEventListener('touchmove', onTouchMove, { passive: true });
        window.addEventListener('touchend', onTouchEnd, { passive: true });
        window.addEventListener('touchcancel', onTouchCancel, { passive: true });

        function destroy() {
            destroyed = true;
            onTouchCancel();
            closePopup();
            root.removeEventListener('touchstart', onTouchStart);
            window.removeEventListener('touchmove', onTouchMove);
            window.removeEventListener('touchend', onTouchEnd);
            window.removeEventListener('touchcancel', onTouchCancel);
            clearRoot();
        }

        return { destroy: destroy, cancel: cancelAll, rows: rowsEl };
    }

    global.FeelimeDirectLayout = { mount: mount };
})(typeof window !== 'undefined' ? window : this);
