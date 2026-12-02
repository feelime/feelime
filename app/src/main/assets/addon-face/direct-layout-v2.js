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

    var ICONS = {
        backspace: '<path d="M9 5h12v14H9l-7-7zM12 9l6 6m0-6l-6 6"/>',
        enter: '<path d="M20 5v9H5m5-5l-5 5 5 5"/>',
        shift: '<path d="M12 3l8 8h-5v9H9v-9H4z"/>',
        globe: '<circle cx="12" cy="12" r="9"/><path d="M3 12h18M12 3c5 5 5 13 0 18-5-5-5-13 0-18z"/>',
        keyboard: '<rect x="2" y="5" width="20" height="14" rx="2"/><path d="M5 9h2m2 0h2m2 0h2m2 0h2M5 13h2m2 0h2m2 0h2m2 0h2M7 16h10"/>',
        symbols: '<path d="M8 3L6 21M18 3l-2 18M3 9h18M2 15h18"/>'
    };

    function inherited(key) { return key.inheritGestures !== false; }
    function isBackspace(key) { return key.tap && key.tap.type === 'edit' && key.tap.name === 'backspace'; }
    function isSwitch(key) { return key.tap && key.tap.type === 'system' && key.tap.name === 'imeSwitch'; }
    function isSpace(key) { return key.tap && key.tap.type === 'text' && key.tap.text === ' '; }
    function letter(key) {
        var text = key.tap && key.tap.type === 'text' ? key.tap.text : '';
        return /^[a-z]$/i.test(text || '') ? text : '';
    }
    function binding(key, gesture) {
        if (Object.prototype.hasOwnProperty.call(key, gesture)) return key[gesture];
        if (!inherited(key)) return null;
        if (gesture === 'up' && key.altText) return {type:'text',text:key.altText};
        if (gesture === 'down' && letter(key)) return {type:'text',text:letter(key).toUpperCase()};
        if (isBackspace(key) && gesture === 'up') return {type:'edit',name:'deleteBeforeCursor'};
        if (isBackspace(key) && gesture === 'down') return {type:'edit',name:'undoDeleteBeforeCursor'};
        if (isSwitch(key) && gesture === 'hold') return {type:'system',name:'keyboardMenu'};
        if (key.tap && key.tap.type === 'edit' && key.tap.name === 'shift' && gesture === 'hold') return {type:'edit',name:'capsLock'};
        if (gesture === 'hold' && letter(key)) {
            var values = [], up = binding(key, 'up');
            if (up && up.type === 'text') values.push(up.text);
            values.push(letter(key).toUpperCase(), letter(key).toLowerCase());
            return {type:'choices',items:values.filter(function (value,index) { return values.indexOf(value) === index; })
                .map(function (value,index) { return {id:'choice_'+index,label:value,text:value}; })};
        }
        return null;
    }

    // 仅设置已校验的变量/字体值。颜色按根主题切换，不重新生成键帽。
    function applyStyle(node, style) {
        if (!style) return;
        node.classList.add('d2-styled');
        var colors = {color:'ink',backgroundColor:'bg',altColor:'alt-ink',pressedBackgroundColor:'pressed'};
        Object.keys(colors).forEach(function (name) {
            if (!style[name]) return;
            var value = style[name];
            ['light','dark'].forEach(function (theme) {
                var color = typeof value === 'string' ? value : value[theme];
                if (color) node.style.setProperty('--d2-'+colors[name]+'-'+theme, color);
            });
        });
        var main = node.querySelector('.d2-label, .d2-ime-main, .kb-main, .t9-group, .agent-engine-group');
        var alt = node.querySelector('.d2-alt, .d2-ime-alt, .kb-alt, .t9-sup, .agent-engine-alt');
        var family = style.fontFamily === 'user' ? 'var(--kb-font, system-ui)' : style.fontFamily;
        [main,alt].forEach(function (part) { if (part && family) part.style.fontFamily = family; });
        if (main && style.fontSize) { main.style.fontSize = 'calc('+style.fontSize+'px * var(--keycap-font-scale, 1))'; main.style.height='auto'; }
        if (alt && style.altFontSize) { alt.style.fontSize = 'calc('+style.altFontSize+'px * var(--keycap-font-scale, 1))'; alt.style.height='auto'; }
        if (main && style.fontWeight) main.style.fontWeight = String(style.fontWeight);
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
        var capsLock = false;
        var motionOwner = null;
        var faces = [];
        var shiftKeys = [];

        function syncShift() {
            shiftKeys.forEach(function (node) {
                node.classList.toggle('shift-on', shiftOnce || capsLock);
                node.classList.toggle('caps-lock', capsLock);
            });
        }

        var hadRootClass = root.classList.contains('d2-root');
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
            if (action && action.type === 'edit' && (action.name === 'shift' || action.name === 'capsLock')) {
                if (action.name === 'capsLock') { capsLock = !capsLock; shiftOnce = false; }
                else if (capsLock) { capsLock = false; shiftOnce = false; }
                else shiftOnce = !shiftOnce;
                syncShift();
                record(key, gesture, choiceId, { status: 'applied' });
                return;
            }
            if ((shiftOnce || capsLock) && gesture === 'tap') {
                if (letter(key)) action = {type:'text',text:letter(key).toUpperCase()};
                else if (shiftOnce && key.up) action = key.up;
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
                element: keyNodes[key.id],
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
            if (s.repeatTimer) clearInterval(s.repeatTimer);
            s.holdTimer = s.repeatTimer = null;
            finishMotion(s);
            if (s.spaceHold) s.spaceHold.end(true);
            if (opts.onRelease) opts.onRelease(s.key, s.keyEl);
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
            var items = binding(key, 'hold').items;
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
                motion: null,
                direction: null,
                repeatTimer: null,
            };
            sessions[s.id] = s;
            keyEl.classList.add('active-touch');
            if (opts.onPress) opts.onPress(key, keyEl);
            var hold = binding(key, 'hold');
            if (!hold && inherited(key) && isSpace(key) && opts.spaceHold) {
                s.holdTimer = setTimeout(function () {
                    if (destroyed || sessions[s.id] !== s) return;
                    s.spaceHold = opts.spaceHold();
                    if (s.spaceHold) {
                        s.consumed = true;
                        record(key, 'hold', null, {status:'applied'});
                    }
                }, 350);
            }
            if (!hold && inherited(key) && isBackspace(key)) {
                s.holdTimer = setTimeout(function () {
                    s.consumed = true;
                    s.repeatTimer = setInterval(function () { apply(key, 'hold', key.tap, null); }, 75);
                }, holdMs + 40);
            }
            if ((hold && hold.type === 'none') || (!hold && !inherited(key))) {
                s.holdTimer = setTimeout(function () {
                    if (destroyed || sessions[s.id] !== s) return;
                    s.consumed = true;
                    record(key, 'hold', null, {status:'unbound'});
                }, holdMs);
            }
            if (hold && hold.type !== 'none') {
                s.holdTimer = setTimeout(function () {
                    if (destroyed || sessions[s.id] !== s) return;
                    if (hold.type === 'choices') {
                        // 同一时刻只保留一个候选弹层；第二根手指的长按
                        // 直接作废，避免两个 owner 抢同一个 index。
                        if (popup) { s.consumed = true; s.keyEl.classList.remove('active-touch'); return; }
                        s.popupMode = true;
                        openPopup(key, keyEl, s.id);
                    } else {
                        s.consumed = true;
                        s.keyEl.classList.remove('active-touch');
                        apply(key, 'hold', hold, null);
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
                // 在源事件取消合成 click，切层后无需吞掉下一个无关点击。
                event.preventDefault();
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
                var dx = p.x - s.startX, dy = p.y - s.startY;
                if (s.spaceHold) { s.spaceHold.move(dy); return; }
                if (s.motion) { s.motion.move(p.x); return; }
                if (s.consumed && !s.repeatTimer) return;
                if (Math.sqrt(dx*dx+dy*dy) < SWIPE_PX) return;
                if (s.holdTimer) clearTimeout(s.holdTimer);
                if (s.repeatTimer) clearInterval(s.repeatTimer);
                s.holdTimer = s.repeatTimer = null;
                if (!s.direction) s.direction = Math.abs(dx) > Math.abs(dy) ? 'horizontal' : (dy < 0 ? 'up' : 'down');
                if (s.direction === 'horizontal') {
                    s.consumed = true;
                    if (motionOwner !== null && motionOwner !== s.id) return;
                    var mode = s.key.horizontalGesture || (inherited(s.key) ? (isBackspace(s.key) ? 'delete' : ((letter(s.key) || (s.key.tap && s.key.tap.text === ' ')) ? 'cursor' : 'none')) : 'none');
                    if (mode !== 'none') startMotion(s, p, mode);
                }
            });
        }

        function startMotion(s, p, mode) {
            var dx = p.x-s.startX, dy = p.y-s.startY;
            var adapter = mode === 'delete' ? opts.deleteGesture : opts.cursorGesture;
            if (!adapter || (mode === 'delete' && dx >= 0)) return;
            var channel = adapter(s.key, {id:s.id,element:s.keyEl});
            if (!channel) return;
            motionOwner = s.id;
            var unit = 36 / Math.max(1, Math.min(5, Number(opts.scrubSpeed) || 3));
            var crossing = s.startX + dx/(Math.sqrt(dx*dx+dy*dy) || SWIPE_PX)*SWIPE_PX;
            var direction = dx > 0 ? 1 : -1;
            var base = crossing-direction*unit;
            var steps = direction, net = mode === 'delete' ? 1 : direction, retry = false;
            if (mode === 'delete') channel.remove(1); else channel.move(direction);
            s.motion = {
                move:function (x) {
                    var targetSteps = Math.trunc((x-base)/unit);
                    if (targetSteps === steps && !retry) return;
                    retry = false; steps = targetSteps;
                    if (mode === 'cursor') {
                        var delta = targetSteps-net; net = targetSteps;
                        while (delta) { var batch=Math.max(-256,Math.min(256,delta)); channel.move(batch); delta-=batch; }
                    } else {
                        var target = Math.max(0,-targetSteps), change=target-net; net=target;
                        while (change>0) { var count=Math.min(16,change); channel.remove(count); change-=count; }
                        while (change<0) {
                            if (channel.restore() === false) { retry=true; break; }
                            change++;
                        }
                        if (change<0) net=target-change;
                    }
                },
                end:function () {
                    if (channel.end) channel.end();
                    record(s.key,'horizontal',null,{status:'applied',effect:mode==='delete'?{deletedCount:net}:{cursorSteps:net}});
                }
            };
        }

        function finishMotion(s) {
            if (s.motion) { s.motion.end(); s.motion=null; }
            if (motionOwner === s.id) motionOwner=null;
        }

        function onTouchEnd(event) {
            var changed = event.changedTouches ? Array.prototype.slice.call(event.changedTouches) : [];
            changed.forEach(function (touch) {
                var s = sessions[touch.identifier];
                if (!s) return;
                var p = pointOf(touch);
                if (s.holdTimer) clearTimeout(s.holdTimer);
                s.holdTimer = null;
                if (s.repeatTimer) clearInterval(s.repeatTimer);
                if (s.motion) s.motion.move(p.x);
                finishMotion(s);
                if (s.spaceHold) s.spaceHold.end(false);
                if (opts.onRelease) opts.onRelease(s.key, s.keyEl);
                s.keyEl.classList.remove('active-touch');
                delete sessions[s.id];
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
                    var item = binding(s.key, 'hold').items.filter(function (it) {
                        return it.id === chosen.dataset.choiceId;
                    })[0];
                    if (item) apply(s.key, 'hold', { type: 'text', text: item.text }, item.id);
                    else record(s.key, 'hold', null, { status: 'cancelled' });
                    return;
                }
                var dx = p.x - s.startX;
                var dy = p.y - s.startY;
                if (Math.abs(dx) >= SWIPE_PX && Math.abs(dx) > Math.abs(dy)) return;
                if (s.direction === 'up' || s.direction === 'down' || (Math.abs(dy) >= SWIPE_PX && Math.abs(dy) >= Math.abs(dx))) {
                    var gesture = s.direction === 'up' || s.direction === 'down' ? s.direction : (dy < 0 ? 'up' : 'down');
                    apply(s.key, gesture, binding(s.key, gesture), null);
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
        var keyNodes = {};
        var rowsEl = [];
        if (opts.renderRows !== false) clearRoot();

        function createKey(key) {
            keysById[key.id] = key;
            var keyEl = el('button', 'kb-key kb-letter d2-key');
            keyEl.type = 'button';
            keyEl.dataset.keyId = key.id;
            keyEl.style.flexGrow = String(key.width || 1);
            keyEl.addEventListener('click',function () { apply(key,'tap',key.tap,null); });
            keyNodes[key.id] = keyEl;
            var dynamic = key.face === 'imeSwitch' || (!key.face && isSwitch(key));
            if (dynamic) keyEl.classList.add('d2-ime');
            if (key.tap && (key.tap.type === 'system' || key.tap.type === 'edit')) keyEl.classList.add('d2-special');
            if (isSpace(key)) keyEl.classList.add('d2-space');
            var alt = el('span', dynamic ? 'cn-sub d2-ime-alt' : 'kb-alt d2-alt');
            alt.textContent = key.altText || '';
            keyEl.appendChild(alt);
            var label = el('span', dynamic ? 'cn-main d2-ime-main' : 'kb-main d2-label');
            var icon = key.icon;
            if (!icon && isBackspace(key)) icon='backspace';
            if (!icon && key.tap && key.tap.type==='edit' && key.tap.name==='enter') icon='enter';
            if (!icon && key.tap && key.tap.type==='edit' && key.tap.name==='shift') icon='shift';
            if (icon && ICONS[icon]) {
                label.classList.add('d2-icon');
                label.innerHTML='<svg viewBox="0 0 24 24" width="1em" height="1em" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">'+ICONS[icon]+'</svg>';
            } else label.textContent=key.label;
            keyEl.setAttribute('aria-label',key.label);
            keyEl.appendChild(label);
            if (dynamic) faces.push({key:key,main:label,alt:alt,icon:icon});
            applyStyle(keyEl,key.style);
            if (key.tap && key.tap.type === 'edit' && key.tap.name === 'shift') {
                keyEl.classList.add('d2-shift');
                shiftKeys.push(keyEl);
            }
            refreshFaces();
            return keyEl;
        }

        function refreshFaces() {
            faces.forEach(function (face) {
                var labels = opts.imeSwitchLabels ? opts.imeSwitchLabels(face.key) : {main:'中',alt:'英'};
                if (!face.icon || face.icon === 'none') face.main.textContent=labels.main;
                face.main.classList.toggle('kb-label-long',String(labels.main || '').length>2);
                face.alt.textContent=labels.alt;
            });
        }

        (rows || []).forEach(function (row) {
            var rowEl = el('div', 'kb-row d2-row');
            (row.keys || []).forEach(function (key) {
                rowEl.appendChild(createKey(key));
            });
            rowsEl.push(rowEl);
            root.appendChild(rowEl);
        });

        root.addEventListener('touchstart', onTouchStart, { passive: false });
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
            if (!hadRootClass) root.classList.remove('d2-root');
        }

        return { destroy: destroy, cancel: cancelAll, rows: rowsEl, createKey: createKey, refreshFaces: refreshFaces };
    }

    global.FeelimeDirectLayout = { mount: mount, applyStyle: applyStyle };
})(typeof window !== 'undefined' ? window : this);
