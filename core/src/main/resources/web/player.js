(function () {
    'use strict';

    let publicConfig = {
        serverName: 'GBC Minecraft Server',
        whitelistMode: 'web_auth',
        webAuthWindowMinutes: 30,
        floodgatePrefix: '',
        allowRegistration: true,
        signInEnabled: false,
        shopEnabled: false,
        couponEnabled: false,
        leaderboardEnabled: false,
        announcement: { enabled: false, level: 'info', title: '', content: '' }
    };

    let currentUser = null;
    let cachedShopItems = [];
    let pendingPurchaseItem = null;
    let currentLbSort = 'points';
    let notificationTimer = null;

    function t(text, vars) {
        if (window.GBCI18N && typeof window.GBCI18N.t === 'function') {
            return window.GBCI18N.t(text, vars);
        }
        return String(text == null ? '' : text);
    }

    function esc(s) {
        return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) {
            return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
        });
    }

    function showNotification(msg, type) {
        const el = document.getElementById('notification');
        if (!el) return;
        el.textContent = t(msg);
        el.className = 'notification show ' + (type || 'info');
        clearTimeout(notificationTimer);
        notificationTimer = setTimeout(function () {
            el.classList.remove('show');
        }, 3200);
    }

    function setLoading(show) {
        const el = document.getElementById('loading-overlay');
        if (el) el.style.display = show ? 'flex' : 'none';
    }

    function fmtDuration(ms) {
        const sec = Math.floor((ms || 0) / 1000);
        const h = Math.floor(sec / 3600);
        const m = Math.floor((sec % 3600) / 60);
        return h + ' ' + t('小时') + ' ' + m + ' ' + t('分钟');
    }

    function fmtIsoDate(iso) {
        if (!iso) return t('从未登录');
        const d = new Date(iso);
        if (isNaN(d.getTime())) return iso;
        return d.toLocaleString(undefined, { hour12: false });
    }

    async function api(url, opts) {
        const target = url.startsWith('/') ? url.slice(1) : url;
        try {
            const res = await fetch(target, Object.assign({
                credentials: 'same-origin',
                headers: { 'Content-Type': 'application/json' }
            }, opts));
            const text = await res.text();
            try {
                return text ? JSON.parse(text) : { success: res.ok };
            } catch (e) {
                return { success: false, message: '服务端返回了非 JSON 响应 (HTTP ' + res.status + ')' };
            }
        } catch (e) {
            return { success: false, message: '网络请求失败，请检查服务端连接' };
        }
    }

    function announcementHash(ann) {
        return [ann.level || 'info', ann.title || '', ann.content || ''].join('|');
    }

    function renderAnnouncementState() {
        const ann = publicConfig.announcement || {};
        const enabled = Boolean(ann.enabled && ann.content);
        const bells = [
            document.getElementById('login-announcement-bell-btn'),
            document.getElementById('player-announcement-bell-btn')
        ];
        const readKey = 'gbc_plugins_ann_read';
        const hash = announcementHash(ann);
        const isUnread = enabled && localStorage.getItem(readKey) !== hash;

        bells.forEach(function (btn) {
            if (!btn) return;
            btn.hidden = !enabled;
            btn.classList.toggle('has-unread', isUnread);
        });

        const badge = document.getElementById('announcement-modal-badge');
        const title = document.getElementById('announcement-modal-title');
        const content = document.getElementById('announcement-modal-content');
        const icon = document.getElementById('announcement-modal-icon');
        const levelMap = {
            info: { label: '公告通知', icon: 'fa-bullhorn' },
            warning: { label: '维护提醒', icon: 'fa-triangle-exclamation' },
            important: { label: '重要公告', icon: 'fa-circle-exclamation' }
        };
        const meta = levelMap[ann.level] || levelMap.info;
        if (badge) badge.textContent = t(meta.label);
        if (icon) icon.className = 'fas ' + meta.icon;
        if (title) title.textContent = ann.title || t('系统公告');
        if (content) content.textContent = ann.content || '';
    }

    window.openAnnouncementModal = function () {
        const modal = document.getElementById('announcement-modal');
        if (!modal) return;
        renderAnnouncementState();
        modal.style.display = 'flex';
        modal.setAttribute('aria-hidden', 'false');
        const ann = publicConfig.announcement || {};
        if (ann.enabled && ann.content) {
            localStorage.setItem('gbc_plugins_ann_read', announcementHash(ann));
            renderAnnouncementState();
        }
    };

    window.closeAnnouncementModal = function () {
        const modal = document.getElementById('announcement-modal');
        if (!modal) return;
        modal.style.display = 'none';
        modal.setAttribute('aria-hidden', 'true');
    };

    window.togglePasswordVisibility = function (btn) {
        const input = btn && btn.parentElement ? btn.parentElement.querySelector('input') : null;
        if (!input) return;
        const icon = btn.querySelector('i');
        if (input.type === 'password') {
            input.type = 'text';
            if (icon) icon.className = 'fas fa-eye-slash';
        } else {
            input.type = 'password';
            if (icon) icon.className = 'fas fa-eye';
        }
    };

    window.openRegisterModal = function () {
        if (!publicConfig.allowRegistration) {
            showNotification('服务器当前未开放网页自助注册', 'warning');
            return;
        }
        const modal = document.getElementById('register-modal');
        if (!modal) return;
        modal.style.display = 'flex';
        modal.setAttribute('aria-hidden', 'false');
    };

    window.closeRegisterModal = function () {
        const modal = document.getElementById('register-modal');
        if (!modal) return;
        modal.style.display = 'none';
        modal.setAttribute('aria-hidden', 'true');
    };

    function applyFeatureVisibility() {
        const regWrap = document.getElementById('register-link-wrap');
        if (regWrap) regWrap.style.display = publicConfig.allowRegistration ? '' : 'none';

        const navSign = document.getElementById('nav-sign-page');
        const navShop = document.getElementById('nav-shop');
        const navCoupon = document.getElementById('nav-coupon');
        const navLb = document.getElementById('nav-leaderboard');
        if (navSign) navSign.hidden = !publicConfig.signInEnabled;
        if (navShop) navShop.hidden = !publicConfig.shopEnabled;
        if (navCoupon) navCoupon.hidden = !publicConfig.couponEnabled;
        if (navLb) navLb.hidden = !publicConfig.leaderboardEnabled;

        const qSign = document.getElementById('quick-sign-btn');
        const qShop = document.getElementById('quick-shop-btn');
        const qCoupon = document.getElementById('quick-coupon-btn');
        if (qSign) qSign.hidden = !publicConfig.signInEnabled;
        if (qShop) qShop.hidden = !publicConfig.shopEnabled;
        if (qCoupon) qCoupon.hidden = !publicConfig.couponEnabled;

        const showPoints = publicConfig.signInEnabled || publicConfig.shopEnabled;
        const rowPoints = document.getElementById('summary-row-points');
        const rowStreak = document.getElementById('summary-row-streak');
        const rowTotal = document.getElementById('summary-row-total-days');
        if (rowPoints) rowPoints.style.display = showPoints ? '' : 'none';
        if (rowStreak) rowStreak.style.display = publicConfig.signInEnabled ? '' : 'none';
        if (rowTotal) rowTotal.style.display = publicConfig.signInEnabled ? '' : 'none';
    }

    function showLoginView() {
        const lp = document.getElementById('login-page');
        const ms = document.getElementById('main-system');
        if (lp) lp.style.display = '';
        if (ms) ms.style.display = 'none';
    }

    function showMainView() {
        const lp = document.getElementById('login-page');
        const ms = document.getElementById('main-system');
        if (lp) lp.style.display = 'none';
        if (ms) ms.style.display = 'grid';
    }

    function renderUserProfile(u) {
        currentUser = u;
        document.getElementById('username-display').textContent = u.name;
        document.getElementById('overview-username').textContent = u.name;
        const statusMap = { active: '已激活', inactive: '待激活', banned: '已封禁' };
        document.getElementById('user-status').textContent = t(statusMap[u.status] || u.status);

        document.getElementById('overview-online-time').textContent = fmtDuration(u.onlineTimeMs);
        document.getElementById('center-user-points').textContent = String(u.points || 0);
        document.getElementById('center-sign-streak').textContent = String(u.consecutiveDays || 0);
        document.getElementById('center-sign-total').textContent = String(u.totalDays || 0);
        document.getElementById('center-last-login').textContent = fmtIsoDate(u.lastLogin);

        document.getElementById('sign-stat-points').textContent = String(u.points || 0);
        document.getElementById('sign-stat-streak').textContent = (u.consecutiveDays || 0) + ' ' + t('天');
        document.getElementById('sign-stat-total').textContent = (u.totalDays || 0) + ' ' + t('天');
        document.getElementById('sign-stat-last').textContent = u.lastSign || t('暂无记录');
        document.getElementById('shop-user-points').textContent = String(u.points || 0);

        const modeMap = { web_auth: '网页授权白名单', static: '静态白名单', off: '白名单已关闭' };
        document.getElementById('overview-wl-mode').textContent = t(modeMap[publicConfig.whitelistMode] || publicConfig.whitelistMode);

        const pill = document.getElementById('auth-status-pill');
        const pillText = document.getElementById('auth-status-text');
        const hint = document.getElementById('overview-auth-hint');
        const refreshBtn = document.getElementById('refresh-auth-btn');

        if (publicConfig.whitelistMode === 'web_auth') {
            if (refreshBtn) refreshBtn.style.display = '';
            const now = Date.now();
            if (u.authorizedUntil && u.authorizedUntil > now) {
                const remainMins = Math.max(1, Math.ceil((u.authorizedUntil - now) / 60000));
                if (pill) pill.className = 'server-status online';
                if (pillText) pillText.textContent = t('已授权进服');
                if (hint) hint.textContent = t('当前进服白名单授权有效，剩余约') + ' ' + remainMins + ' ' + t('分钟，可直接连接游戏服务器。');
            } else {
                if (pill) pill.className = 'server-status offline';
                if (pillText) pillText.textContent = t('授权已过期');
                if (hint) hint.textContent = t('进服授权窗口已过期，点击下方“刷新进服授权”即可立即重新获取。');
            }
        } else if (publicConfig.whitelistMode === 'static') {
            if (refreshBtn) refreshBtn.style.display = 'none';
            if (pill) pill.className = 'server-status online';
            if (pillText) pillText.textContent = t('白名单有效');
            if (hint) hint.textContent = t('当前为静态白名单模式，账号处于已激活状态即可随时进入服务器。');
        } else {
            if (refreshBtn) refreshBtn.style.display = 'none';
            if (pill) pill.className = 'server-status online';
            if (pillText) pillText.textContent = t('自由进服');
            if (hint) hint.textContent = t('服务器当前未开启白名单限制，可直接进入游戏。');
        }
    }

    async function loadServerStatus() {
        const res = await api('/api/status');
        if (!res.success) return;
        const pill = document.getElementById('live-online-pill');
        const motd = document.getElementById('live-server-motd');
        const ver = document.getElementById('live-server-version');
        const playersEl = document.getElementById('live-online-players');
        if (pill) pill.textContent = t('在线') + ' ' + (res.onlinePlayers || 0) + ' / ' + (res.maxPlayers || 0);
        if (motd) motd.textContent = res.motd || t('服务器运行正常');
        if (ver) ver.textContent = res.version ? (t('服务端版本：') + res.version) : '';
        if (playersEl) {
            const list = Array.isArray(res.players) ? res.players : [];
            if (list.length === 0) {
                playersEl.innerHTML = '<span class="player-chip">' + esc(t('当前暂无在线玩家')) + '</span>';
            } else {
                playersEl.innerHTML = list.map(function (p) {
                    return '<span class="player-chip">' + esc(p) + '</span>';
                }).join('');
            }
        }
    }

    async function loadPublicConfig() {
        const res = await api('/api/public-config');
        if (!res.success) return;
        publicConfig = Object.assign(publicConfig, res);
        applyFeatureVisibility();
        renderAnnouncementState();
    }

    async function loadMe() {
        const res = await api('/api/player/me');
        if (!res.success || !res.user) {
            currentUser = null;
            showLoginView();
            return false;
        }
        renderUserProfile(res.user);
        showMainView();
        await loadServerStatus();
        return true;
    }

    window.refreshOverview = async function () {
        setLoading(true);
        await Promise.all([loadPublicConfig(), loadMe()]);
        setLoading(false);
        showNotification('已刷新最新数据', 'success');
    };

    window.refreshWebAuth = async function () {
        const res = await api('/api/player/refresh-auth', { method: 'POST', body: '{}' });
        if (!res.success) {
            showNotification(res.message || '刷新授权失败', 'error');
            return;
        }
        if (res.user) renderUserProfile(res.user);
        showNotification(res.message || '进服白名单授权已刷新', 'success');
    };

    window.doPlayerLogin = async function () {
        const username = document.getElementById('login-username').value.trim();
        const password = document.getElementById('login-password').value;
        if (!username || !password) {
            showNotification('请输入用户名和密码', 'warning');
            return;
        }
        setLoading(true);
        const res = await api('/api/auth/login', {
            method: 'POST',
            body: JSON.stringify({ username: username, password: password })
        });
        setLoading(false);
        if (!res.success) {
            showNotification(res.message || '登录失败', 'error');
            return;
        }
        document.getElementById('login-password').value = '';
        showNotification('登录成功，进服白名单授权已生效', 'success');
        await loadMe();
        switchPage('user-center');
    };

    window.doPlayerRegister = async function () {
        const username = document.getElementById('reg-username').value.trim();
        const password = document.getElementById('reg-password').value;
        const confirmPass = document.getElementById('reg-password-confirm').value;
        if (!username || !password) {
            showNotification('请填写完整的注册信息', 'warning');
            return;
        }
        if (password !== confirmPass) {
            showNotification('两次输入的密码不一致', 'warning');
            return;
        }
        setLoading(true);
        const res = await api('/api/auth/register', {
            method: 'POST',
            body: JSON.stringify({ username: username, password: password })
        });
        setLoading(false);
        if (!res.success) {
            showNotification(res.message || '注册失败', 'error');
            return;
        }
        closeRegisterModal();
        document.getElementById('login-username').value = username;
        document.getElementById('reg-password').value = '';
        document.getElementById('reg-password-confirm').value = '';
        showNotification(res.message || '注册成功，请登录', 'success');
    };

    window.doPlayerLogout = async function () {
        await api('/api/auth/logout', { method: 'POST', body: '{}' });
        currentUser = null;
        showLoginView();
        showNotification('已退出登录', 'info');
    };

    window.switchPage = function (pageId) {
        const pages = ['user-center', 'sign-page', 'shop', 'coupon', 'leaderboard', 'account'];
        pages.forEach(function (id) {
            const el = document.getElementById(id);
            if (el) el.style.display = id === pageId ? 'block' : 'none';
        });
        document.querySelectorAll('.sidebar .nav-item[data-page]').forEach(function (item) {
            item.classList.toggle('active', item.getAttribute('data-page') === pageId);
        });
        const titleMap = {
            'user-center': '账户概览',
            'sign-page': '每日签到',
            'shop': '积分商城',
            'coupon': '兑换码',
            'leaderboard': '排行榜',
            'account': '账号安全'
        };
        const pt = document.getElementById('page-title');
        if (pt) pt.textContent = t(titleMap[pageId] || '账户概览');

        if (pageId === 'sign-page' && publicConfig.signInEnabled) loadSignHistory();
        if (pageId === 'shop' && publicConfig.shopEnabled) loadShopItems();
        if (pageId === 'leaderboard' && publicConfig.leaderboardEnabled) loadLeaderboard(currentLbSort);
    };

    async function loadSignHistory() {
        const res = await api('/api/player/sign-history');
        const box = document.getElementById('sign-history-list');
        if (!box) return;
        const dates = res.success && Array.isArray(res.dates) ? res.dates : [];
        if (dates.length === 0) {
            box.innerHTML = '<span class="gbc-inline-note">' + esc(t('暂无签到记录')) + '</span>';
            return;
        }
        box.innerHTML = dates.map(function (d) {
            return '<span class="history-chip"><i aria-hidden="true" class="fas fa-check"></i> ' + esc(d) + '</span>';
        }).join('');
    }

    window.doSignIn = async function () {
        const res = await api('/api/player/sign', { method: 'POST', body: '{}' });
        showNotification(res.message || (res.success ? '签到成功' : '签到失败'), res.success ? 'success' : 'warning');
        if (res.success) {
            await loadMe();
            await loadSignHistory();
        }
    };

    window.loadShopItems = async function () {
        const res = await api('/api/shop/items');
        cachedShopItems = res.success && Array.isArray(res.items) ? res.items : [];
        renderShopGrid();
    };

    window.renderShopGrid = function () {
        const grid = document.getElementById('shop-items-grid');
        const countEl = document.getElementById('shop-item-count');
        if (!grid) return;
        const q = (document.getElementById('player-shop-search') ? document.getElementById('player-shop-search').value : '').trim().toLowerCase();
        const filtered = cachedShopItems.filter(function (it) {
            if (!q) return true;
            return (it.name || '').toLowerCase().includes(q)
                || (it.itemId || '').toLowerCase().includes(q)
                || (it.description || '').toLowerCase().includes(q);
        });
        if (countEl) countEl.textContent = filtered.length + ' ' + t('件商品');
        if (filtered.length === 0) {
            grid.innerHTML = '<div class="gbc-empty-state"><i class="fas fa-store-slash"></i><p>' + esc(t('暂无可兑换商品')) + '</p></div>';
            return;
        }
        grid.innerHTML = filtered.map(function (it) {
            const soldOut = it.stock !== null && it.stock <= 0;
            const stockText = it.stock === null ? t('库存无限') : (t('剩余库存：') + it.stock);
            return '<article class="shop-card-item">'
                + '<div>'
                + '<div class="shop-card-top">'
                + '<img class="shop-card-icon" src="/images/default_item.png" alt="">'
                + '<div><div class="shop-card-title">' + esc(it.name) + '</div>'
                + '<div class="shop-card-sub">' + esc(it.itemId) + ' × ' + it.amount + '</div></div>'
                + '</div>'
                + (it.description ? '<p class="shop-card-desc" style="margin-top:10px;">' + esc(it.description) + '</p>' : '')
                + '</div>'
                + '<div class="shop-card-foot">'
                + '<div><div class="shop-price-tag">' + it.points + ' ' + esc(t('积分')) + '</div>'
                + '<div class="shop-stock-tag">' + esc(stockText) + '</div></div>'
                + '<button type="button" class="action-button primary" ' + (soldOut ? 'disabled' : '') + ' data-buy-id="' + esc(it.id) + '">'
                + esc(soldOut ? t('已售罄') : t('兑换'))
                + '</button>'
                + '</div>'
                + '</article>';
        }).join('');

        grid.querySelectorAll('[data-buy-id]').forEach(function (btn) {
            btn.addEventListener('click', function () {
                const id = btn.getAttribute('data-buy-id');
                const item = cachedShopItems.find(function (x) { return x.id === id; });
                if (item) openPurchaseModal(item);
            });
        });
    };

    function openPurchaseModal(item) {
        pendingPurchaseItem = item;
        const modal = document.getElementById('purchase-modal');
        const desc = document.getElementById('purchase-modal-desc');
        if (desc) {
            desc.textContent = t('确定消耗') + ' ' + item.points + ' ' + t('积分兑换') + ' 「' + item.name + '」 (' + item.itemId + ' × ' + item.amount + ')？';
        }
        if (modal) {
            modal.style.display = 'flex';
            modal.setAttribute('aria-hidden', 'false');
        }
    }

    window.closePurchaseModal = function () {
        pendingPurchaseItem = null;
        const modal = document.getElementById('purchase-modal');
        if (modal) {
            modal.style.display = 'none';
            modal.setAttribute('aria-hidden', 'true');
        }
    };

    window.confirmPurchase = async function () {
        if (!pendingPurchaseItem) return;
        const itemId = pendingPurchaseItem.id;
        closePurchaseModal();
        setLoading(true);
        const res = await api('/api/shop/purchase', {
            method: 'POST',
            body: JSON.stringify({ itemId: itemId })
        });
        setLoading(false);
        showNotification(res.message || (res.success ? '购买成功' : '购买失败'), res.success ? 'success' : 'error');
        if (res.success) {
            await Promise.all([loadMe(), loadShopItems()]);
        }
    };

    window.doRedeemCoupon = async function () {
        const input = document.getElementById('coupon-code-input');
        const code = input ? input.value.trim() : '';
        if (!code) {
            showNotification('请输入兑换码', 'warning');
            return;
        }
        setLoading(true);
        const res = await api('/api/coupon/redeem', {
            method: 'POST',
            body: JSON.stringify({ code: code })
        });
        setLoading(false);
        showNotification(res.message || (res.success ? '兑换成功' : '兑换失败'), res.success ? 'success' : 'error');
        if (res.success && input) input.value = '';
    };

    window.loadLeaderboard = async function (sort) {
        currentLbSort = sort || 'points';
        const btnP = document.getElementById('lb-btn-points');
        const btnT = document.getElementById('lb-btn-time');
        if (btnP) btnP.classList.toggle('primary', currentLbSort === 'points');
        if (btnT) btnT.classList.toggle('primary', currentLbSort === 'time');

        const res = await api('/api/leaderboard?sort=' + encodeURIComponent(currentLbSort));
        const body = document.getElementById('leaderboard-body');
        if (!body) return;
        const entries = res.success && Array.isArray(res.entries) ? res.entries : [];
        if (entries.length === 0) {
            body.innerHTML = '<tr><td colspan="5" style="text-align:center;opacity:0.7;">' + esc(t('暂无排行数据')) + '</td></tr>';
            return;
        }
        body.innerHTML = entries.map(function (e) {
            const rankCls = e.rank <= 3 ? ('rank-badge rank-' + e.rank) : 'rank-badge';
            return '<tr>'
                + '<td><span class="' + rankCls + '">' + e.rank + '</span></td>'
                + '<td><strong>' + esc(e.name) + '</strong></td>'
                + '<td>' + (e.points || 0) + '</td>'
                + '<td>' + (e.totalDays || 0) + '</td>'
                + '<td>' + esc(fmtDuration(e.onlineTimeMs)) + '</td>'
                + '</tr>';
        }).join('');
    };

    window.doChangePassword = async function () {
        const oldPassword = document.getElementById('old-password').value;
        const newPassword = document.getElementById('new-password').value;
        const confirmPass = document.getElementById('confirm-new-password').value;
        if (!oldPassword || !newPassword) {
            showNotification('请填写原密码和新密码', 'warning');
            return;
        }
        if (newPassword !== confirmPass) {
            showNotification('两次输入的新密码不一致', 'warning');
            return;
        }
        setLoading(true);
        const res = await api('/api/auth/password', {
            method: 'POST',
            body: JSON.stringify({ oldPassword: oldPassword, newPassword: newPassword })
        });
        setLoading(false);
        showNotification(res.message || (res.success ? '密码已修改' : '修改失败'), res.success ? 'success' : 'error');
        if (res.success) {
            document.getElementById('old-password').value = '';
            document.getElementById('new-password').value = '';
            document.getElementById('confirm-new-password').value = '';
        }
    };

    document.addEventListener('keydown', function (e) {
        if (e.key === 'Enter') {
            const loginPage = document.getElementById('login-page');
            const regModal = document.getElementById('register-modal');
            if (regModal && regModal.style.display === 'flex') {
                doPlayerRegister();
            } else if (loginPage && loginPage.style.display !== 'none') {
                doPlayerLogin();
            }
        }
    });

    async function bootstrap() {
        await loadPublicConfig();
        await loadMe();
        const splash = document.getElementById('page-splash');
        if (splash) splash.style.display = 'none';
        document.body.classList.remove('loading');
        const ann = publicConfig.announcement || {};
        if (ann.enabled && ann.content && localStorage.getItem('gbc_plugins_ann_read') !== announcementHash(ann)) {
            openAnnouncementModal();
        }
    }

    bootstrap();
})();
