(function () {
    'use strict';

    const root = document.documentElement;
    const reducedMotion = window.matchMedia
        && window.matchMedia('(prefers-reduced-motion: reduce)').matches;

    root.classList.add('effects-loading');

    function finishPageEntrance() {
        window.setTimeout(() => {
            root.classList.add('effects-ready');
            window.setTimeout(() => {
                root.classList.remove('effects-loading');
            }, reducedMotion ? 0 : 300);
        }, reducedMotion ? 0 : 360);
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', finishPageEntrance, { once: true });
    } else {
        finishPageEntrance();
    }

    function getEffectTarget(node) {
        return node instanceof Element
            ? node.closest('button, a, .nav-item, .modal-tab, .close-button, .mail-scene-tab, .mail-mode-btn, .mail-vp-btn, .mail-var-chip, .md-select-trigger, .md-select-option, [role="button"]')
            : null;
    }

    function createClickEffect(event, keyboardTriggered) {
        if (reducedMotion) return;

        const target = getEffectTarget(event.target);
        if (!target || target.matches(':disabled, .disabled')) return;

        const rect = target.getBoundingClientRect();
        if (!rect.width || !rect.height) return;

        const x = keyboardTriggered ? rect.width / 2 : event.clientX - rect.left;
        const y = keyboardTriggered ? rect.height / 2 : event.clientY - rect.top;
        const size = Math.max(rect.width, rect.height) * 1.35;

        // effect-host 的 position:relative + overflow:hidden 只对 static 元素安全：
        // 绝对定位按钮（密码眼睛、弹窗关闭按钮）会被强行拉回文档流导致点击丢失、按钮错位；
        // 已定位元素（relative/absolute/fixed/sticky）本身就能作为 ripple 的包含块。
        if (window.getComputedStyle(target).position === 'static') {
            target.classList.add('effect-host');
        }
        const ripple = document.createElement('span');
        ripple.className = 'effect-ripple';
        ripple.style.width = `${size}px`;
        ripple.style.height = `${size}px`;
        ripple.style.left = `${x - size / 2}px`;
        ripple.style.top = `${y - size / 2}px`;
        ripple.addEventListener('animationend', () => ripple.remove(), { once: true });
        target.appendChild(ripple);
        // 表单切换会中断动画，兜底清除已隐藏按钮内的反馈元素。
        window.setTimeout(() => ripple.remove(), 600);

    }

    document.addEventListener('pointerdown', (event) => {
        if (event.isPrimary && event.button === 0) createClickEffect(event, false);
    }, { passive: true });

    document.addEventListener('click', (event) => {
        if (event.detail === 0) createClickEffect(event, true);
    });

    function initializeRevealEffects() {
        if (reducedMotion || !('IntersectionObserver' in window)) return;

        const selector = [
            '#introduction > .container',
            '.server-card',
            '.shop-item-card',
            '.status-board',
            '.login-card'
        ].join(',');

        const observer = new IntersectionObserver((entries) => {
            entries.forEach((entry) => {
                if (!entry.isIntersecting) return;
                entry.target.classList.add('effect-visible');
                observer.unobserve(entry.target);
            });
        }, { threshold: 0.05, rootMargin: '0px 0px -16px' });

        function enroll(container) {
            if (!(container instanceof Element) && container !== document) return;
            const nodes = container.matches?.(selector)
                ? [container]
                : Array.from(container.querySelectorAll(selector));
            nodes.forEach((node, index) => {
                if (node.classList.contains('effect-reveal')) return;
                const delay = Math.min(index, 5) * 35;
                if (delay > 0) node.style.setProperty('--reveal-delay', `${delay}ms`);
                node.classList.add('effect-reveal');
                observer.observe(node);
            });
        }

        enroll(document);
        const mutationObserver = new MutationObserver((mutations) => {
            mutations.forEach((mutation) => {
                mutation.addedNodes.forEach((node) => enroll(node));
            });
        });
        const observationRoot = document.body || document.documentElement;
        if (observationRoot) {
            mutationObserver.observe(observationRoot, { childList: true, subtree: true });
        }
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', initializeRevealEffects, { once: true });
    } else {
        initializeRevealEffects();
    }

    // MD3 美化下拉菜单（渐进增强原生 <select>，保持 value/change 事件与表单 100% 兼容）
    function initializeMDSelects() {
        if (!document.body || !document.body.classList.contains('system-page')) return;

        const nativeValueDesc = Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value');
        const nativeIndexDesc = Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'selectedIndex');
        const enhanced = new WeakMap();
        let openState = null;
        let menuSeq = 0;

        function closeActiveMenu(restoreFocus = false) {
            if (!openState) return;
            const { wrapper, trigger, menu, onDocPointer, onKey, onScrollOrResize } = openState;
            openState = null;
            wrapper.classList.remove('is-open');
            trigger.setAttribute('aria-expanded', 'false');
            menu.remove();
            document.removeEventListener('pointerdown', onDocPointer, true);
            document.removeEventListener('keydown', onKey, true);
            window.removeEventListener('resize', onScrollOrResize);
            window.removeEventListener('scroll', onScrollOrResize, true);
            if (restoreFocus) trigger.focus();
        }

        function createArrowSVG() {
            const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
            svg.setAttribute('viewBox', '0 0 24 24');
            svg.setAttribute('aria-hidden', 'true');
            svg.setAttribute('class', 'md-select-arrow');
            const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
            path.setAttribute('fill', 'currentColor');
            path.setAttribute('d', 'M7.41 8.59 12 13.17l4.59-4.58L18 10l-6 6-6-6z');
            svg.appendChild(path);
            return svg;
        }

        function createCheckSVG() {
            const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
            svg.setAttribute('viewBox', '0 0 24 24');
            svg.setAttribute('aria-hidden', 'true');
            svg.setAttribute('class', 'md-select-check');
            const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
            path.setAttribute('fill', 'currentColor');
            path.setAttribute('d', 'M9 16.17 4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z');
            svg.appendChild(path);
            return svg;
        }

        function enhanceSelect(select) {
            if (!(select instanceof HTMLSelectElement)) return;
            if (enhanced.has(select) || select.multiple || select.hasAttribute('data-native-select')) return;
            if (!select.parentNode) return;

            const wrapper = document.createElement('div');
            wrapper.className = 'md-select';

            const trigger = document.createElement('button');
            trigger.type = 'button';
            trigger.className = 'md-select-trigger';
            trigger.setAttribute('role', 'combobox');
            trigger.setAttribute('aria-haspopup', 'listbox');
            trigger.setAttribute('aria-expanded', 'false');
            const labelSpan = document.createElement('span');
            labelSpan.className = 'md-select-label';
            trigger.append(labelSpan, createArrowSVG());

            select.parentNode.insertBefore(wrapper, select);
            wrapper.append(select, trigger);
            select.classList.add('md-select-native');
            select.tabIndex = -1;
            select.setAttribute('aria-hidden', 'true');

            // 同步关联标签的无障碍名称
            const explicitLabel = select.id ? document.querySelector(`label[for="${CSS.escape(select.id)}"]`) : null;
            const ariaLabel = select.getAttribute('aria-label') || explicitLabel?.textContent?.trim();
            if (ariaLabel) trigger.setAttribute('aria-label', ariaLabel);

            function syncTrigger() {
                const selected = select.options[select.selectedIndex] || select.options[0];
                const rawText = selected ? selected.textContent.trim() : '';
                labelSpan.textContent = window.GBCI18N?.t ? window.GBCI18N.t(rawText) : rawText;
                trigger.disabled = Boolean(select.disabled);
            }

            if (nativeValueDesc?.set && nativeValueDesc?.get) {
                Object.defineProperty(select, 'value', {
                    configurable: true,
                    get() { return nativeValueDesc.get.call(this); },
                    set(val) {
                        nativeValueDesc.set.call(this, val);
                        syncTrigger();
                    }
                });
            }
            if (nativeIndexDesc?.set && nativeIndexDesc?.get) {
                Object.defineProperty(select, 'selectedIndex', {
                    configurable: true,
                    get() { return nativeIndexDesc.get.call(this); },
                    set(val) {
                        nativeIndexDesc.set.call(this, val);
                        syncTrigger();
                    }
                });
            }

            function openMenu() {
                if (trigger.disabled) return;
                if (openState && openState.select === select) {
                    closeActiveMenu(true);
                    return;
                }
                closeActiveMenu(false);

                const menuId = `md-select-menu-${++menuSeq}`;
                const menu = document.createElement('div');
                menu.id = menuId;
                menu.className = 'md-select-menu';
                menu.setAttribute('role', 'listbox');
                trigger.setAttribute('aria-controls', menuId);

                const optionButtons = [];
                let activeIdx = Math.max(0, select.selectedIndex);

                Array.from(select.options).forEach((opt, idx) => {
                    const btn = document.createElement('button');
                    btn.type = 'button';
                    btn.className = 'md-select-option';
                    btn.setAttribute('role', 'option');
                    const isSelected = idx === select.selectedIndex;
                    btn.setAttribute('aria-selected', String(isSelected));
                    btn.disabled = opt.disabled;
                    const text = document.createElement('span');
                    const rawText = opt.textContent.trim();
                    text.textContent = window.GBCI18N?.t ? window.GBCI18N.t(rawText) : rawText;
                    btn.append(text, createCheckSVG());
                    btn.addEventListener('click', (event) => {
                        event.preventDefault();
                        event.stopPropagation();
                        if (opt.disabled) return;
                        const changed = select.selectedIndex !== idx;
                        select.selectedIndex = idx;
                        syncTrigger();
                        closeActiveMenu(true);
                        if (changed) select.dispatchEvent(new Event('change', { bubbles: true }));
                    });
                    btn.addEventListener('pointerenter', () => {
                        setActiveIndex(idx);
                    });
                    menu.appendChild(btn);
                    optionButtons.push(btn);
                });

                function setActiveIndex(nextIdx) {
                    if (!optionButtons.length) return;
                    const clamped = Math.max(0, Math.min(optionButtons.length - 1, nextIdx));
                    activeIdx = clamped;
                    optionButtons.forEach((b, i) => b.classList.toggle('is-active', i === clamped));
                    const activeBtn = optionButtons[clamped];
                    if (activeBtn) {
                        const top = activeBtn.offsetTop;
                        const bottom = top + activeBtn.offsetHeight;
                        if (top < menu.scrollTop) menu.scrollTop = top - 6;
                        else if (bottom > menu.scrollTop + menu.clientHeight) menu.scrollTop = bottom - menu.clientHeight + 6;
                    }
                }

                document.body.appendChild(menu);
                const rect = trigger.getBoundingClientRect();
                const menuWidth = Math.min(Math.max(rect.width, 168), window.innerWidth - 16);
                menu.style.width = `${menuWidth}px`;
                const menuHeight = Math.min(menu.scrollHeight || 220, 280);
                const spaceBelow = window.innerHeight - rect.bottom - 10;
                const spaceAbove = rect.top - 10;
                const openAbove = spaceBelow < menuHeight && spaceAbove > spaceBelow;
                const left = Math.max(8, Math.min(rect.left, window.innerWidth - menuWidth - 8));
                menu.style.left = `${left}px`;
                if (openAbove) {
                    menu.classList.add('is-above');
                    menu.style.top = `${Math.max(8, rect.top - menuHeight - 6)}px`;
                } else {
                    menu.style.top = `${Math.min(window.innerHeight - menuHeight - 8, rect.bottom + 6)}px`;
                }

                wrapper.classList.add('is-open');
                trigger.setAttribute('aria-expanded', 'true');
                setActiveIndex(activeIdx);

                const onDocPointer = (event) => {
                    if (menu.contains(event.target) || wrapper.contains(event.target)) return;
                    closeActiveMenu(false);
                };
                const onKey = (event) => {
                    if (event.key === 'Escape') {
                        event.preventDefault();
                        closeActiveMenu(true);
                    } else if (event.key === 'ArrowDown') {
                        event.preventDefault();
                        setActiveIndex(activeIdx + 1);
                    } else if (event.key === 'ArrowUp') {
                        event.preventDefault();
                        setActiveIndex(activeIdx - 1);
                    } else if (event.key === 'Home') {
                        event.preventDefault();
                        setActiveIndex(0);
                    } else if (event.key === 'End') {
                        event.preventDefault();
                        setActiveIndex(optionButtons.length - 1);
                    } else if (event.key === 'Enter' || event.key === ' ') {
                        event.preventDefault();
                        optionButtons[activeIdx]?.click();
                    } else if (event.key === 'Tab') {
                        closeActiveMenu(false);
                    }
                };
                const openedAt = performance.now();
                const onScrollOrResize = (event) => {
                    if (performance.now() - openedAt < 120) return;
                    if (event.target === menu || (event.target instanceof Node && menu.contains(event.target))) return;
                    closeActiveMenu(false);
                };

                document.addEventListener('pointerdown', onDocPointer, true);
                document.addEventListener('keydown', onKey, true);
                window.addEventListener('resize', onScrollOrResize);
                window.addEventListener('scroll', onScrollOrResize, true);
                openState = { select, wrapper, trigger, menu, onDocPointer, onKey, onScrollOrResize };
            }

            trigger.addEventListener('click', (event) => {
                event.preventDefault();
                event.stopPropagation();
                openMenu();
            });
            trigger.addEventListener('keydown', (event) => {
                if (['ArrowDown', 'ArrowUp', 'Enter', ' '].includes(event.key) && !(openState && openState.select === select)) {
                    event.preventDefault();
                    openMenu();
                }
            });
            select.addEventListener('change', syncTrigger);
            select.addEventListener('focus', () => trigger.focus());

            const optObserver = new MutationObserver(syncTrigger);
            optObserver.observe(select, { childList: true, subtree: true, characterData: true, attributes: true, attributeFilter: ['disabled'] });

            syncTrigger();
            enhanced.set(select, { syncTrigger });
        }

        function scan(rootNode) {
            if (!(rootNode instanceof Element) && rootNode !== document) return;
            if (rootNode instanceof HTMLSelectElement) {
                enhanceSelect(rootNode);
                return;
            }
            rootNode.querySelectorAll?.('select').forEach(enhanceSelect);
        }

        scan(document);
        const selectMutation = new MutationObserver((records) => {
            records.forEach((record) => {
                record.addedNodes.forEach((node) => {
                    if (node instanceof Element) scan(node);
                });
            });
        });
        selectMutation.observe(document.body, { childList: true, subtree: true });

        document.addEventListener('gbcserver:languagechange', () => {
            document.querySelectorAll('select').forEach((select) => {
                enhanced.get(select)?.syncTrigger();
            });
        });
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', initializeMDSelects, { once: true });
    } else {
        initializeMDSelects();
    }
})();
