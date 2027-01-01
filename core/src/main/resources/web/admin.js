(function () {
    'use strict';

    const USERS_PAGE_SIZE = 20;
    const COUPONS_PAGE_SIZE = 20;

    let usersPage = 1;
    let usersTotal = 0;
    let couponsPage = 1;
    let couponsTotal = 0;
    let cachedShopItems = [];
    let currentConfig = {};
    let currentUserAction = null;
    let confirmCallback = null;
    let filterDebounce = null;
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

    const BASE = window.location.pathname.endsWith('/') ? '../' : './';

    async function api(url, opts) {
        const target = BASE + (url.startsWith('/') ? url.slice(1) : url);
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

    window.openModalById = function (id) {
        const el = document.getElementById(id);
        if (!el) return;
        el.style.display = 'flex';
        el.setAttribute('aria-hidden', 'false');
    };

    window.closeModalById = function (id) {
        const el = document.getElementById(id);
        if (!el) return;
        el.style.display = 'none';
        el.setAttribute('aria-hidden', 'true');
    };

    function askConfirm(title, msg, onConfirm) {
        document.getElementById('confirm-modal-title').textContent = t(title);
        document.getElementById('confirm-modal-msg').textContent = msg;
        confirmCallback = onConfirm;
        openModalById('confirm-modal');
    }

    document.getElementById('confirm-modal-ok').addEventListener('click', function () {
        const fn = confirmCallback;
        confirmCallback = null;
        closeModalById('confirm-modal');
        if (typeof fn === 'function') fn();
    });

    function showAuthView(configured) {
        document.getElementById('login-page').style.display = '';
        document.getElementById('main-system').style.display = 'none';
        document.getElementById('admin-login-card').style.display = configured ? 'block' : 'none';
        document.getElementById('admin-setup-panel').style.display = configured ? 'none' : 'block';
    }

    function showConsoleView(username) {
        document.getElementById('login-page').style.display = 'none';
        document.getElementById('main-system').style.display = 'grid';
        document.getElementById('admin-name-display').textContent = username || t('管理员');
    }

    async function checkAdminStatus() {
        const st = await api('/api/admin/status');
        if (!st || !st.success) {
            showAuthView(true);
            return;
        }
        if (!st.configured) {
            showAuthView(false);
            return;
        }
        if (!st.authenticated) {
            showAuthView(true);
            return;
        }
        showConsoleView(st.username);
        await loadAllInitial();
    }

    async function loadAllInitial() {
        await Promise.all([loadOverview(), loadUsers(), loadConfig(), loadMaterials()]);
    }

    window.doAdminSetup = async function () {
        const username = document.getElementById('setup-username').value.trim();
        const password = document.getElementById('setup-password').value;
        if (!username || !password) {
            showNotification('请填写管理员账户和密码', 'warning');
            return;
        }
        setLoading(true);
        const res = await api('/api/admin/setup', {
            method: 'POST',
            body: JSON.stringify({ username: username, password: password })
        });
        setLoading(false);
        if (!res.success) {
            showNotification(res.message || '初始化失败', 'error');
            return;
        }
        showNotification('管理员初始化成功', 'success');
        await checkAdminStatus();
    };

    window.doAdminLogin = async function () {
        const username = document.getElementById('adm-login-user').value.trim();
        const password = document.getElementById('adm-login-pass').value;
        if (!username || !password) {
            showNotification('请输入管理员用户名和密码', 'warning');
            return;
        }
        setLoading(true);
        const res = await api('/api/admin/login', {
            method: 'POST',
            body: JSON.stringify({ username: username, password: password })
        });
        setLoading(false);
        if (!res.success) {
            showNotification(res.message || '登录失败', 'error');
            return;
        }
        document.getElementById('adm-login-pass').value = '';
        showNotification('管理员登录成功', 'success');
        await checkAdminStatus();
    };

    window.doAdminLogout = async function () {
        await api('/api/admin/logout', { method: 'POST', body: '{}' });
        showAuthView(true);
        showNotification('已退出管理员会话', 'info');
    };

    window.switchPage = function (pageId) {
        const pages = ['user-center', 'shop', 'coupons', 'admin-config'];
        pages.forEach(function (id) {
            const el = document.getElementById(id);
            if (el) el.style.display = id === pageId ? 'block' : 'none';
        });
        document.querySelectorAll('.sidebar .nav-item[data-page]').forEach(function (item) {
            item.classList.toggle('active', item.getAttribute('data-page') === pageId);
        });
        const titleMap = {
            'user-center': '用户管理',
            'shop': '积分商城',
            'coupons': '兑换码管理',
            'admin-config': '运行配置'
        };
        document.getElementById('page-title').textContent = t(titleMap[pageId] || '用户管理');
        if (pageId === 'user-center') refreshUsersAndOverview();
        if (pageId === 'shop') loadShop();
        if (pageId === 'coupons') loadCoupons();
        if (pageId === 'admin-config') loadConfig();
    };

    async function loadOverview() {
        const res = await api('/api/admin/overview');
        if (!res.success) return;
        document.getElementById('ov-total-users').textContent = String(res.totalUsers || 0);
        document.getElementById('ov-active-users').textContent = String(res.activeUsers || 0);
        document.getElementById('ov-banned-users').textContent = String(res.bannedUsers || 0);
        document.getElementById('ov-online-players').textContent = (res.onlinePlayers || 0) + ' / ' + (res.maxPlayers || 0);
        const badge = document.getElementById('storage-badge');
        if (badge && res.storageBackend) {
            badge.textContent = String(res.storageBackend).toUpperCase() + ' ' + t('存储');
        }
    }

    async function loadMaterials() {
        const res = await api('/api/admin/materials');
        if (!res.success || !Array.isArray(res.items)) return;
        const dl = document.getElementById('mc-materials');
        if (!dl) return;
        dl.innerHTML = res.items.map(function (m) {
            return '<option value="' + esc(m) + '"></option>';
        }).join('');
    }

    window.refreshUsersAndOverview = async function () {
        await Promise.all([loadOverview(), loadUsers()]);
    };

    window.onUserFilterChange = function () {
        clearTimeout(filterDebounce);
        filterDebounce = setTimeout(function () {
            usersPage = 1;
            loadUsers();
        }, 220);
    };

    window.changeUsersPage = function (delta) {
        const totalPages = Math.max(1, Math.ceil(usersTotal / USERS_PAGE_SIZE));
        const next = usersPage + delta;
        if (next < 1 || next > totalPages) return;
        usersPage = next;
        loadUsers();
    };

    async function loadUsers() {
        const q = (document.getElementById('user-search-input') ? document.getElementById('user-search-input').value : '').trim();
        const st = document.getElementById('user-status-filter') ? document.getElementById('user-status-filter').value : 'all';
        const offset = (usersPage - 1) * USERS_PAGE_SIZE;
        const url = '/api/admin/users?limit=' + USERS_PAGE_SIZE + '&offset=' + offset
            + '&q=' + encodeURIComponent(q)
            + '&status=' + encodeURIComponent(st);
        const res = await api(url);
        const body = document.getElementById('users-table-body');
        if (!body) return;
        if (!res.success) {
            body.innerHTML = '<tr><td colspan="6" style="text-align:center;">' + esc(t(res.message || '加载失败')) + '</td></tr>';
            return;
        }
        usersTotal = res.total || 0;
        const totalPages = Math.max(1, Math.ceil(usersTotal / USERS_PAGE_SIZE));
        document.getElementById('users-page-info').textContent = t('第') + ' ' + usersPage + ' / ' + totalPages + ' ' + t('页') + '（' + t('共') + ' ' + usersTotal + ' ' + t('条') + '）';
        document.getElementById('users-prev-btn').disabled = usersPage <= 1;
        document.getElementById('users-next-btn').disabled = usersPage >= totalPages;

        const users = Array.isArray(res.users) ? res.users : [];
        if (users.length === 0) {
            body.innerHTML = '<tr><td colspan="6" style="text-align:center;opacity:0.7;">' + esc(t('暂无匹配的玩家记录')) + '</td></tr>';
            return;
        }
        const statusLabel = { active: '正常激活', inactive: '待激活', banned: '已封禁' };
        body.innerHTML = users.map(function (u) {
            const stKey = u.status || 'inactive';
            const toggleBtn = stKey === 'banned'
                ? '<button type="button" class="mini-btn" data-act="unban" data-user="' + esc(u.name) + '">' + esc(t('解封')) + '</button>'
                : (stKey === 'active'
                    ? '<button type="button" class="mini-btn danger" data-act="ban" data-user="' + esc(u.name) + '">' + esc(t('封禁')) + '</button>'
                    : '<button type="button" class="mini-btn" data-act="activate" data-user="' + esc(u.name) + '">' + esc(t('激活')) + '</button>');
            return '<tr>'
                + '<td><strong>' + esc(u.name) + '</strong></td>'
                + '<td><span class="status-pill ' + esc(stKey) + '">' + esc(t(statusLabel[stKey] || stKey)) + '</span></td>'
                + '<td>' + (u.points || 0) + '</td>'
                + '<td>' + (u.totalDays || 0) + '</td>'
                + '<td>' + esc(fmtDuration(u.onlineTimeMs)) + '</td>'
                + '<td><div class="row-actions">'
                + '<button type="button" class="mini-btn" data-act="points" data-user="' + esc(u.name) + '">' + esc(t('调积分')) + '</button>'
                + '<button type="button" class="mini-btn" data-act="password" data-user="' + esc(u.name) + '">' + esc(t('改密码')) + '</button>'
                + toggleBtn
                + '<button type="button" class="mini-btn danger" data-act="delete" data-user="' + esc(u.name) + '">' + esc(t('删除')) + '</button>'
                + '</div></td>'
                + '</tr>';
        }).join('');

        body.querySelectorAll('[data-act]').forEach(function (btn) {
            btn.addEventListener('click', function () {
                const act = btn.getAttribute('data-act');
                const username = btn.getAttribute('data-user');
                handleUserRowAction(act, username);
            });
        });
    }

    function handleUserRowAction(act, username) {
        if (act === 'points' || act === 'password') {
            currentUserAction = { action: act, username: username };
            document.getElementById('user-action-title').textContent = act === 'points' ? t('调整玩家积分') : t('重置玩家密码');
            document.getElementById('user-action-sub').textContent = t('目标玩家：') + username;
            document.getElementById('ua-points-wrap').style.display = act === 'points' ? 'flex' : 'none';
            document.getElementById('ua-pass-wrap').style.display = act === 'password' ? 'flex' : 'none';
            document.getElementById('ua-pass-val').value = '';
            openModalById('user-action-modal');
            return;
        }
        if (act === 'ban' || act === 'delete') {
            const msg = act === 'ban'
                ? (t('确认封禁玩家') + ' ' + username + '？')
                : (t('确认永久删除玩家') + ' ' + username + '？' + t('此操作不可恢复。'));
            askConfirm(act === 'ban' ? '确认封禁' : '确认删除', msg, function () {
                executeUserAction({ action: act, username: username });
            });
            return;
        }
        executeUserAction({ action: act, username: username });
    }

    window.submitUserActionModal = async function () {
        if (!currentUserAction) return;
        const payload = { action: currentUserAction.action, username: currentUserAction.username };
        if (currentUserAction.action === 'points') {
            payload.amount = parseInt(document.getElementById('ua-points-val').value || '0', 10);
            payload.absolute = document.getElementById('ua-points-abs').checked;
        } else if (currentUserAction.action === 'password') {
            payload.password = document.getElementById('ua-pass-val').value;
            if (!payload.password) {
                showNotification('请输入新密码', 'warning');
                return;
            }
        }
        closeModalById('user-action-modal');
        await executeUserAction(payload);
    };

    async function executeUserAction(payload) {
        setLoading(true);
        const res = await api('/api/admin/users/action', {
            method: 'POST',
            body: JSON.stringify(payload)
        });
        setLoading(false);
        showNotification(res.message || (res.success ? '操作已生效' : '操作失败'), res.success ? 'success' : 'error');
        if (res.success) await refreshUsersAndOverview();
    }

    window.openCreateUserModal = function () {
        document.getElementById('modal-new-user').value = '';
        document.getElementById('modal-new-pass').value = '';
        openModalById('create-user-modal');
    };

    window.submitCreateUser = async function () {
        const username = document.getElementById('modal-new-user').value.trim();
        const password = document.getElementById('modal-new-pass').value;
        if (!username) {
            showNotification('请输入玩家游戏名', 'warning');
            return;
        }
        closeModalById('create-user-modal');
        await executeUserAction({ action: 'create', username: username, password: password });
    };

    // ==================== 积分商城 ====================

    window.loadShop = async function () {
        const res = await api('/api/admin/shop');
        if (!res.success) return;
        cachedShopItems = Array.isArray(res.items) ? res.items : [];
        const banner = document.getElementById('shop-disabled-banner');
        if (banner) banner.hidden = Boolean(res.enabled);
        renderShopGrid();
    };

    window.renderShopGrid = function () {
        const grid = document.getElementById('admin-shop-grid');
        const countEl = document.getElementById('admin-shop-count');
        if (!grid) return;
        const q = (document.getElementById('admin-shop-search') ? document.getElementById('admin-shop-search').value : '').trim().toLowerCase();
        const list = cachedShopItems.filter(function (it) {
            if (!q) return true;
            return (it.name || '').toLowerCase().includes(q) || (it.itemId || '').toLowerCase().includes(q);
        });
        if (countEl) countEl.textContent = list.length + ' ' + t('件商品');
        if (list.length === 0) {
            grid.innerHTML = '<div class="gbc-empty-state"><p>' + esc(t('暂无商品记录，点击右上角“上架商品”添加')) + '</p></div>';
            return;
        }
        grid.innerHTML = list.map(function (it) {
            const stockText = it.stock === null ? t('无限') : String(it.stock);
            return '<article class="shop-card-item">'
                + '<div>'
                + '<div class="shop-card-top">'
                + '<img class="shop-card-icon" src="/images/default_item.png" alt="">'
                + '<div><strong>' + esc(it.name) + '</strong>'
                + '<div style="font-size:12px;opacity:0.72;">' + esc(it.itemId) + ' × ' + it.amount + '</div></div>'
                + '</div>'
                + (it.description ? '<p style="font-size:13px;opacity:0.8;margin-top:8px;">' + esc(it.description) + '</p>' : '')
                + '</div>'
                + '<div class="shop-card-foot">'
                + '<div><strong>' + it.points + ' ' + esc(t('积分')) + '</strong> · ' + esc(t('库存')) + ': ' + esc(stockText) + '</div>'
                + '<div class="row-actions">'
                + '<button type="button" class="mini-btn" data-edit-shop="' + esc(it.id) + '">' + esc(t('编辑')) + '</button>'
                + '<button type="button" class="mini-btn danger" data-del-shop="' + esc(it.id) + '">' + esc(t('下架')) + '</button>'
                + '</div>'
                + '</div>'
                + '</article>';
        }).join('');

        grid.querySelectorAll('[data-edit-shop]').forEach(function (btn) {
            btn.addEventListener('click', function () {
                const id = btn.getAttribute('data-edit-shop');
                const item = cachedShopItems.find(function (x) { return x.id === id; });
                if (item) openShopModal(item);
            });
        });
        grid.querySelectorAll('[data-del-shop]').forEach(function (btn) {
            btn.addEventListener('click', function () {
                const id = btn.getAttribute('data-del-shop');
                const item = cachedShopItems.find(function (x) { return x.id === id; });
                askConfirm('确认下架商品', t('确认下架商品') + ' 「' + (item ? item.name : id) + '」？', function () {
                    deleteShopItem(id);
                });
            });
        });
    };

    window.openShopModal = function (item) {
        const isEdit = Boolean(item);
        document.getElementById('shop-modal-title').textContent = isEdit ? t('编辑商品') : t('上架新商品');
        document.getElementById('sm-id').value = isEdit ? item.id : '';
        document.getElementById('sm-name').value = isEdit ? item.name : '';
        document.getElementById('sm-item-id').value = isEdit ? item.itemId : '';
        document.getElementById('sm-amount').value = isEdit ? item.amount : 1;
        document.getElementById('sm-points').value = isEdit ? item.points : 10;
        document.getElementById('sm-stock').value = (isEdit && item.stock !== null) ? item.stock : '';
        document.getElementById('sm-desc').value = isEdit ? (item.description || '') : '';
        openModalById('shop-item-modal');
    };

    window.submitShopModal = async function () {
        const id = document.getElementById('sm-id').value.trim();
        const stockRaw = document.getElementById('sm-stock').value.trim();
        const payload = {
            id: id || undefined,
            name: document.getElementById('sm-name').value.trim(),
            itemId: document.getElementById('sm-item-id').value.trim(),
            amount: parseInt(document.getElementById('sm-amount').value || '1', 10),
            points: parseInt(document.getElementById('sm-points').value || '0', 10),
            stock: stockRaw === '' ? null : parseInt(stockRaw, 10),
            description: document.getElementById('sm-desc').value.trim()
        };
        const url = id ? '/api/admin/shop/update' : '/api/admin/shop';
        setLoading(true);
        const res = await api(url, { method: 'POST', body: JSON.stringify(payload) });
        setLoading(false);
        if (!res.success) {
            showNotification(res.message || '保存商品失败', 'error');
            return;
        }
        closeModalById('shop-item-modal');
        showNotification(id ? '商品已更新' : '商品已上架', 'success');
        await loadShop();
    };

    async function deleteShopItem(id) {
        setLoading(true);
        const res = await api('/api/admin/shop/delete', {
            method: 'POST',
            body: JSON.stringify({ id: id })
        });
        setLoading(false);
        showNotification(res.message || (res.success ? '已下架商品' : '下架失败'), res.success ? 'success' : 'error');
        if (res.success) await loadShop();
    }

    // ==================== 兑换码管理 ====================

    window.changeCouponsPage = function (delta) {
        const totalPages = Math.max(1, Math.ceil(couponsTotal / COUPONS_PAGE_SIZE));
        const next = couponsPage + delta;
        if (next < 1 || next > totalPages) return;
        couponsPage = next;
        loadCoupons();
    };

    window.loadCoupons = async function () {
        const offset = (couponsPage - 1) * COUPONS_PAGE_SIZE;
        const res = await api('/api/admin/coupons?limit=' + COUPONS_PAGE_SIZE + '&offset=' + offset);
        const banner = document.getElementById('coupon-disabled-banner');
        if (banner && typeof currentConfig.couponEnabled === 'boolean') {
            banner.hidden = currentConfig.couponEnabled;
        }
        const body = document.getElementById('coupons-table-body');
        if (!body) return;
        if (!res.success) return;
        couponsTotal = res.total || 0;
        const totalPages = Math.max(1, Math.ceil(couponsTotal / COUPONS_PAGE_SIZE));
        document.getElementById('coupons-page-info').textContent = t('第') + ' ' + couponsPage + ' / ' + totalPages + ' ' + t('页') + '（' + t('共') + ' ' + couponsTotal + ' ' + t('条') + '）';
        document.getElementById('coupons-prev-btn').disabled = couponsPage <= 1;
        document.getElementById('coupons-next-btn').disabled = couponsPage >= totalPages;

        const list = Array.isArray(res.coupons) ? res.coupons : [];
        if (list.length === 0) {
            body.innerHTML = '<tr><td colspan="6" style="text-align:center;opacity:0.7;">' + esc(t('暂无兑换码记录')) + '</td></tr>';
            return;
        }
        const now = Date.now();
        body.innerHTML = list.map(function (c) {
            const rewards = (c.items || []).map(function (r) { return r.itemId + ' × ' + r.amount; }).join(', ');
            const expired = c.expiresAt && new Date(c.expiresAt).getTime() < now;
            let badgeCls = 'active';
            let badgeTxt = c.oneTimeUse ? '可用（一次性）' : '可用（每人一次）';
            if (c.used && c.oneTimeUse) {
                badgeCls = 'inactive';
                badgeTxt = '已使用';
            } else if (expired) {
                badgeCls = 'banned';
                badgeTxt = '已过期';
            }
            return '<tr>'
                + '<td><span class="code-chip">' + esc(c.code) + '</span></td>'
                + '<td>' + esc(rewards) + '</td>'
                + '<td>' + esc(c.designatedPlayer || t('不限')) + '</td>'
                + '<td><span class="status-pill ' + badgeCls + '">' + esc(t(badgeTxt)) + '</span></td>'
                + '<td>' + esc(c.expiresAt ? new Date(c.expiresAt).toLocaleString(undefined, { hour12: false }) : '--') + '</td>'
                + '<td><div class="row-actions">'
                + '<button type="button" class="mini-btn" data-copy-code="' + esc(c.code) + '">' + esc(t('复制')) + '</button>'
                + '<button type="button" class="mini-btn danger" data-del-code="' + esc(c.code) + '">' + esc(t('删除')) + '</button>'
                + '</div></td>'
                + '</tr>';
        }).join('');

        body.querySelectorAll('[data-copy-code]').forEach(function (btn) {
            btn.addEventListener('click', function () {
                const code = btn.getAttribute('data-copy-code');
                if (navigator.clipboard && navigator.clipboard.writeText) {
                    navigator.clipboard.writeText(code).then(function () {
                        showNotification('已复制兑换码', 'success');
                    });
                }
            });
        });
        body.querySelectorAll('[data-del-code]').forEach(function (btn) {
            btn.addEventListener('click', function () {
                const code = btn.getAttribute('data-del-code');
                askConfirm('确认删除兑换码', t('确认删除兑换码') + ' ' + code + '？', function () {
                    deleteCoupon(code);
                });
            });
        });
    };

    window.openCouponModal = function () {
        document.getElementById('cm-item-id').value = '';
        document.getElementById('cm-amount').value = '1';
        document.getElementById('cm-bundle').value = '';
        document.getElementById('cm-days').value = '30';
        document.getElementById('cm-player').value = '';
        document.getElementById('cm-code').value = '';
        document.getElementById('cm-onetime').checked = true;
        openModalById('coupon-modal');
    };

    window.submitCreateCoupon = async function () {
        const itemId = document.getElementById('cm-item-id').value.trim();
        const amount = parseInt(document.getElementById('cm-amount').value || '1', 10);
        const bundleRaw = document.getElementById('cm-bundle').value.trim();
        const items = [];
        if (itemId) items.push({ itemId: itemId, amount: amount });
        if (bundleRaw) {
            bundleRaw.split(',').forEach(function (seg) {
                const parts = seg.trim().split('*');
                if (parts[0] && parts[0].trim()) {
                    items.push({ itemId: parts[0].trim(), amount: parseInt(parts[1] || '1', 10) || 1 });
                }
            });
        }
        if (items.length === 0) {
            showNotification('请至少填写一个物品 ID', 'warning');
            return;
        }
        const payload = {
            items: items,
            validDays: parseInt(document.getElementById('cm-days').value || '30', 10),
            designatedPlayer: document.getElementById('cm-player').value.trim(),
            code: document.getElementById('cm-code').value.trim(),
            oneTimeUse: document.getElementById('cm-onetime').checked
        };
        setLoading(true);
        const res = await api('/api/admin/coupons', { method: 'POST', body: JSON.stringify(payload) });
        setLoading(false);
        if (!res.success) {
            showNotification(res.message || '生成兑换码失败', 'error');
            return;
        }
        closeModalById('coupon-modal');
        showNotification('兑换码已生成', 'success');
        await loadCoupons();
    };

    async function deleteCoupon(code) {
        setLoading(true);
        const res = await api('/api/admin/coupons/delete', {
            method: 'POST',
            body: JSON.stringify({ code: code })
        });
        setLoading(false);
        showNotification(res.message || (res.success ? '兑换码已删除' : '删除失败'), res.success ? 'success' : 'error');
        if (res.success) await loadCoupons();
    }

    // ==================== 运行配置 ====================

    async function loadConfig() {
        const res = await api('/api/admin/config');
        if (!res.success || !res.config) return;
        const c = res.config;
        currentConfig = c;
        document.getElementById('cfg-wl-mode').value = c.whitelistMode || 'web_auth';
        document.getElementById('cfg-auth-mins').value = c.webAuthWindowMinutes || 30;
        document.getElementById('cfg-floodgate-prefix').value = c.floodgatePrefix || '';
        document.getElementById('cfg-allow-reg').checked = Boolean(c.allowRegistration);
        document.getElementById('cfg-require-activation').checked = c.requireActivation !== false;
        document.getElementById('cfg-auto-create').checked = Boolean(c.autoCreateUserOnJoin);
        document.getElementById('cfg-signin').checked = Boolean(c.signInEnabled);
        document.getElementById('cfg-shop').checked = Boolean(c.shopEnabled);
        document.getElementById('cfg-coupon').checked = Boolean(c.couponEnabled);
        document.getElementById('cfg-leaderboard').checked = Boolean(c.leaderboardEnabled);
        document.getElementById('cfg-base-pts').value = c.signBasePoints != null ? c.signBasePoints : 10;
        document.getElementById('cfg-streak-pts').value = c.signStreakBonusPerDay != null ? c.signStreakBonusPerDay : 2;
        document.getElementById('cfg-max-streak').value = c.signMaxStreakBonus != null ? c.signMaxStreakBonus : 20;
        document.getElementById('cfg-tz').value = c.signTimezoneOffsetHours != null ? c.signTimezoneOffsetHours : 8;
        document.getElementById('cfg-max-amt').value = c.maxItemAmount != null ? c.maxItemAmount : 2304;
        document.getElementById('cfg-ann-enabled').checked = Boolean(c.announcementEnabled);
        document.getElementById('cfg-ann-level').value = c.announcementLevel || 'info';
        document.getElementById('cfg-ann-title').value = c.announcementTitle || '系统公告';
        document.getElementById('cfg-ann-content').value = c.announcementContent || '';
    }

    window.saveAdminConfig = async function () {
        const payload = {
            whitelistMode: document.getElementById('cfg-wl-mode').value,
            webAuthWindowMinutes: parseInt(document.getElementById('cfg-auth-mins').value || '30', 10),
            floodgatePrefix: document.getElementById('cfg-floodgate-prefix').value.trim(),
            allowRegistration: document.getElementById('cfg-allow-reg').checked,
            requireActivation: document.getElementById('cfg-require-activation').checked,
            autoCreateUserOnJoin: document.getElementById('cfg-auto-create').checked,
            signInEnabled: document.getElementById('cfg-signin').checked,
            shopEnabled: document.getElementById('cfg-shop').checked,
            couponEnabled: document.getElementById('cfg-coupon').checked,
            leaderboardEnabled: document.getElementById('cfg-leaderboard').checked,
            signBasePoints: parseInt(document.getElementById('cfg-base-pts').value || '10', 10),
            signStreakBonusPerDay: parseInt(document.getElementById('cfg-streak-pts').value || '2', 10),
            signMaxStreakBonus: parseInt(document.getElementById('cfg-max-streak').value || '20', 10),
            signTimezoneOffsetHours: parseInt(document.getElementById('cfg-tz').value || '8', 10),
            maxItemAmount: parseInt(document.getElementById('cfg-max-amt').value || '2304', 10),
            announcementEnabled: document.getElementById('cfg-ann-enabled').checked,
            announcementLevel: document.getElementById('cfg-ann-level').value,
            announcementTitle: document.getElementById('cfg-ann-title').value.trim(),
            announcementContent: document.getElementById('cfg-ann-content').value.trim()
        };
        setLoading(true);
        const res = await api('/api/admin/config', { method: 'POST', body: JSON.stringify(payload) });
        setLoading(false);
        if (!res.success) {
            showNotification(res.message || '保存配置失败', 'error');
            return;
        }
        if (res.config) {
            currentConfig = res.config;
        }
        showNotification(res.message || '配置已保存并立即生效', 'success');
    };

    window.changeAdminPassword = async function () {
        const oldPassword = document.getElementById('adm-old-pass').value;
        const newPassword = document.getElementById('adm-new-pass').value;
        if (!oldPassword || !newPassword) {
            showNotification('请填写原密码和新密码', 'warning');
            return;
        }
        setLoading(true);
        const res = await api('/api/admin/password', {
            method: 'POST',
            body: JSON.stringify({ oldPassword: oldPassword, newPassword: newPassword })
        });
        setLoading(false);
        showNotification(res.message || (res.success ? '管理员密码已更新' : '修改失败'), res.success ? 'success' : 'error');
        if (res.success) {
            document.getElementById('adm-old-pass').value = '';
            document.getElementById('adm-new-pass').value = '';
        }
    };

    document.addEventListener('keydown', function (e) {
        if (e.key === 'Enter') {
            const loginCard = document.getElementById('admin-login-card');
            const setupCard = document.getElementById('admin-setup-panel');
            if (loginCard && loginCard.style.display === 'block') {
                doAdminLogin();
            } else if (setupCard && setupCard.style.display === 'block') {
                doAdminSetup();
            }
        }
    });

    async function bootstrap() {
        await checkAdminStatus();
        const splash = document.getElementById('page-splash');
        if (splash) splash.style.display = 'none';
        document.body.classList.remove('loading');
    }

    bootstrap();
})();
