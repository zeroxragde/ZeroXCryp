(() => {
  'use strict';
  const TOKEN_STORAGE_KEY = 'zeroxcryp_token';
  const COLORS = ['#3977F6', '#9C67F5', '#13B889', '#F05D70', '#E7A83E', '#23A8C6'];
  const $ = (selector, root = document) => root.querySelector(selector);
  const authView = $('#authView'), authContent = $('#authContent'), dashboard = $('#dashboard');
  let authMode = 'login', token = '', user = null, vaultKey = null, items = [], section = 'notes', sortMode = 'custom', openMenuId = null, draggedId = null, suppressClickUntil = 0, touchDrag = null, editing = null, detailItem = null;

  function saveSessionToken(value) {
    token = value || '';
    try {
      if (token) localStorage.setItem(TOKEN_STORAGE_KEY, token);
      else localStorage.removeItem(TOKEN_STORAGE_KEY);
    } catch { /* ignore storage restrictions */ }
  }
  function loadSessionToken() {
    try { return localStorage.getItem(TOKEN_STORAGE_KEY) || ''; }
    catch { return ''; }
  }

  function bytesToB64(bytes) {
    let binary = ''; bytes.forEach(value => binary += String.fromCharCode(value)); return btoa(binary);
  }
  function b64ToBytes(value) { return Uint8Array.from(atob(value), char => char.charCodeAt(0)); }
  function b64UrlToBytes(value) {
    const normalized = String(value).replace(/-/g, '+').replace(/_/g, '/');
    const padLen = (4 - (normalized.length % 4)) % 4;
    return b64ToBytes(normalized + '='.repeat(padLen));
  }
  function randomId() {
    if (crypto.randomUUID) return crypto.randomUUID();
    return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, c => { const r = crypto.getRandomValues(new Uint8Array(1))[0] & 15; return (c === 'x' ? r : (r & 3 | 8)).toString(16); });
  }
  async function importVaultKey(vaultKeyB64) {
    if (!vaultKeyB64) return null;
    const raw = b64UrlToBytes(vaultKeyB64);
    return crypto.subtle.importKey('raw', raw, 'AES-GCM', false, ['encrypt', 'decrypt']);
  }
  async function encryptPayload(payload) {
    const nonce = crypto.getRandomValues(new Uint8Array(12));
    const encrypted = await crypto.subtle.encrypt({ name: 'AES-GCM', iv: nonce, tagLength: 128 }, vaultKey, new TextEncoder().encode(JSON.stringify(payload)));
    return { nonce: bytesToB64(nonce), ciphertext: bytesToB64(new Uint8Array(encrypted)) };
  }
  async function decryptPayload(item) {
    const plain = await crypto.subtle.decrypt({ name: 'AES-GCM', iv: b64ToBytes(item.nonce), tagLength: 128 }, vaultKey, b64ToBytes(item.ciphertext));
    return JSON.parse(new TextDecoder().decode(plain));
  }
  async function api(path, options = {}) {
    const headers = { 'Content-Type': 'application/json', ...(options.headers || {}) };
    if (token) headers.Authorization = `Bearer ${token}`;
    const response = await fetch(path, { ...options, headers });
    if (response.status === 204) return null;
    const result = await response.json().catch(() => ({}));
    if (!response.ok) {
      if (response.status === 401 && !path.startsWith('/api/auth/login') && !path.startsWith('/api/auth/register')) {
        saveSessionToken('');
      }
      const detail = Array.isArray(result.detail)
        ? result.detail.map(entry => entry?.msg || '').filter(Boolean).join(' ')
        : result.detail;
      const err = new Error(detail || 'No se pudo conectar con ZeroXCryp.');
      err.status = response.status;
      throw err;
    }
    return result;
  }
  function toast(message, error = false) {
    const node = $('#toast'); node.textContent = message; node.classList.toggle('error', error); node.hidden = false;
    clearTimeout(toast.timer); toast.timer = setTimeout(() => node.hidden = true, 3000);
  }
  function escapeHtml(value = '') {
    return String(value).replace(/[&<>"']/g, char => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[char]);
  }
  function setAuthMode(mode) {
    if (!window.isSecureContext || !crypto.subtle) return;
    authMode = mode;
    document.querySelectorAll('.auth-tab').forEach(button => button.classList.toggle('active', button.dataset.auth === mode));
    renderAuth();
  }
  document.querySelectorAll('.auth-tab').forEach(button => button.addEventListener('click', () => setAuthMode(button.dataset.auth)));
  function authField(label, name, type, placeholder, hint = '', autocomplete = null) {
    const auto = autocomplete || (type === 'password' ? 'new-password' : name === 'email' ? 'email' : 'name');
    if (type === 'password') {
      return `<label class="field">${label}<div class="password-wrap"><input name="${name}" type="password" placeholder="${placeholder}" required autocomplete="${auto}" /><button type="button" class="password-toggle" data-toggle-password="${name}" aria-label="Mostrar u ocultar clave" title="Mostrar u ocultar clave">◉</button></div>${hint ? `<small>${hint}</small>` : ''}</label>`;
    }
    return `<label class="field">${label}<input name="${name}" type="${type}" placeholder="${placeholder}" required autocomplete="${auto}" />${hint ? `<small>${hint}</small>` : ''}</label>`;
  }
  function bindPasswordToggles(root) {
    root.querySelectorAll('[data-toggle-password]').forEach(btn => btn.addEventListener('click', () => {
      const input = btn.closest('.password-wrap')?.querySelector('input');
      if (!input) return;
      const show = input.type === 'password';
      input.type = show ? 'text' : 'password';
      btn.textContent = show ? '⊘' : '◉';
      btn.setAttribute('aria-pressed', String(show));
    }));
  }
  function renderAuth(error = '', status = 0, prefillEmail = '') {
    const isLocked = status === 423;
    const errorHtml = error
      ? `<div class="auth-error${isLocked ? ' locked' : ''}">${escapeHtml(error)}${isLocked ? '<button type="button" class="locked-recover-btn" id="lockedRecoverBtn">Recuperar contraseña por correo →</button>' : ''}</div>`
      : '';
    authContent.innerHTML = authMode === 'login' ? `
      <h2>Qué bueno verte.</h2><p class="auth-sub">Entra a tu espacio personal para ver tus notas y accesos.</p>
      <form id="loginForm">${authField('CORREO ELECTRÓNICO', 'email', 'email', 'tu@correo.com')}${authField('CONTRASEÑA DE CUENTA', 'password', 'password', 'Tu contraseña de cuenta', '', 'current-password')}
      <div class="login-aux-row"><button type="button" id="forgotPasswordBtn" class="forgot-link">¿Olvidaste tu contraseña?</button></div>
      ${errorHtml}<button class="button button-primary auth-submit" type="submit">Entrar a mi espacio&nbsp; →</button></form><p class="auth-foot">Tu bóveda se descifra automáticamente al iniciar sesión en este dispositivo.</p>` : `
      <h2>Crea tu espacio.</h2><p class="auth-sub">Crea tu cuenta para guardar tus notas y accesos cifrados.</p>
      <form id="registerForm">${authField('NOMBRE', 'name', 'text', 'Cómo te llamas')}${authField('CORREO ELECTRÓNICO', 'email', 'email', 'tu@correo.com')}${authField('CONTRASEÑA DE CUENTA', 'password', 'password', '12 caracteres o más')}${authField('CONFIRMAR CONTRASEÑA DE CUENTA', 'password_confirm', 'password', 'Repite tu contraseña de cuenta')}${authField('FRASE DE CIFRADO', 'vault_key', 'password', '8 caracteres o más', 'Se combina con el salt del sistema para cifrar tus datos en MySQL. No volverá a pedirse al iniciar sesión.')}${authField('CONFIRMAR FRASE DE CIFRADO', 'vault_key_confirm', 'password', 'Repite tu frase de cifrado')}
      <p class="auth-error" ${error ? '' : 'hidden'}>${escapeHtml(error)}</p><button class="button button-primary auth-submit" type="submit">Crear mi espacio&nbsp; →</button></form><p class="auth-foot">MySQL almacena un hash de tu contraseña y contenido cifrado con AES-GCM.</p>`;
    if (prefillEmail) {
      const emailInput = authContent.querySelector('input[name="email"]');
      if (emailInput) emailInput.value = prefillEmail;
    }
    bindPasswordToggles(authContent);
    $('#loginForm')?.addEventListener('submit', login);
    $('#registerForm')?.addEventListener('submit', register);
    $('#forgotPasswordBtn')?.addEventListener('click', () => {
      const typed = $('#loginForm input[name="email"]')?.value.trim() || '';
      openRecoveryDialog(typed);
    });
    $('#lockedRecoverBtn')?.addEventListener('click', () => {
      const typed = $('#loginForm input[name="email"]')?.value.trim() || prefillEmail || '';
      openRecoveryDialog(typed);
    });
  }
  async function login(event) {
    event.preventDefault(); const form = new FormData(event.currentTarget);
    const typedEmail = String(form.get('email') || '').trim();
    try {
      const result = await api('/api/auth/login', { method: 'POST', body: JSON.stringify({ email: typedEmail, password: form.get('password') }) });
      saveSessionToken(result.token); user = result;
      vaultKey = await importVaultKey(result.vault_key_b64);
      await openDashboard();
    } catch (error) {
      saveSessionToken(''); user = null; vaultKey = null;
      renderAuth(error.message, error.status || 0, typedEmail);
    }
  }
  function setRecoveryStep(step) {
    const isStep2 = step === 2;
    $('#recoveryStep1').hidden = isStep2;
    $('#recoveryStep2').hidden = !isStep2;
    $('#recoveryEyebrow').textContent = isStep2 ? 'RECUPERACIÓN · PASO 2 DE 2' : 'RECUPERACIÓN · PASO 1 DE 2';
    $('#recoveryTitle').textContent = isStep2 ? 'Nueva contraseña' : 'Recuperar contraseña';
    $('#recoveryStep1Error').hidden = true;
    $('#recoveryStep2Error').hidden = true;
    if (isStep2) {
      const emailVal = $('#recoveryEmail').value.trim();
      if (emailVal && !$('#resetEmail').value.trim()) $('#resetEmail').value = emailVal;
    }
  }
  function openRecoveryDialog(prefillEmail = '') {
    const dialog = $('#recoveryDialog');
    if (!dialog) return;
    $('#recoveryEmail').value = prefillEmail || '';
    $('#resetEmail').value = prefillEmail || '';
    $('#resetCode').value = '';
    $('#resetNewPassword').value = '';
    $('#resetConfirmPassword').value = '';
    $('#recoveryStep1Info').hidden = true;
    $('#recoveryStep1Error').hidden = true;
    $('#recoveryStep2Error').hidden = true;
    setRecoveryStep(1);
    dialog.showModal();
  }
  bindPasswordToggles($('#recoveryDialog'));
  $('#closeRecovery')?.addEventListener('click', () => $('#recoveryDialog').close());
  $('#goToRecoveryStep2')?.addEventListener('click', () => {
    $('#resetEmail').value = $('#recoveryEmail').value.trim();
    setRecoveryStep(2);
  });
  $('#backToRecoveryStep1')?.addEventListener('click', () => {
    const e = $('#resetEmail').value.trim();
    if (e) $('#recoveryEmail').value = e;
    setRecoveryStep(1);
  });
  $('#forgotPasswordForm')?.addEventListener('submit', async event => {
    event.preventDefault();
    const email = $('#recoveryEmail').value.trim();
    const errEl = $('#recoveryStep1Error');
    const infoEl = $('#recoveryStep1Info');
    const btn = $('#sendRecoveryCodeBtn');
    errEl.hidden = true; infoEl.hidden = true;
    if (!email || !email.includes('@')) {
      errEl.textContent = 'Escribe un correo electrónico válido.';
      errEl.hidden = false;
      return;
    }
    btn.disabled = true; btn.textContent = 'Enviando…';
    try {
      const res = await api('/api/auth/forgot-password', { method: 'POST', body: JSON.stringify({ email }) });
      infoEl.textContent = res.message || 'Si el correo está registrado, enviamos un código de 6 dígitos (expira en 15 minutos).';
      infoEl.hidden = false;
      $('#resetEmail').value = email;
      setRecoveryStep(2);
      toast('Revisa tu correo para obtener el código de 6 dígitos.');
    } catch (error) {
      errEl.textContent = error.message;
      errEl.hidden = false;
    } finally {
      btn.disabled = false; btn.textContent = 'Enviar código';
    }
  });
  $('#resetPasswordForm')?.addEventListener('submit', async event => {
    event.preventDefault();
    const email = $('#resetEmail').value.trim();
    const code = $('#resetCode').value.trim();
    const newPassword = $('#resetNewPassword').value;
    const confirmPassword = $('#resetConfirmPassword').value;
    const errEl = $('#recoveryStep2Error');
    const btn = $('#resetPasswordSubmitBtn');
    errEl.hidden = true;
    if (!email || !email.includes('@')) {
      errEl.textContent = 'Escribe un correo electrónico válido.';
      errEl.hidden = false; return;
    }
    if (!/^\d{6}$/.test(code)) {
      errEl.textContent = 'El código debe ser exactamente de 6 dígitos numéricos.';
      errEl.hidden = false; return;
    }
    if (newPassword.length < 12) {
      errEl.textContent = 'La nueva contraseña debe tener al menos 12 caracteres.';
      errEl.hidden = false; return;
    }
    if (newPassword !== confirmPassword) {
      errEl.textContent = 'Las nuevas contraseñas no coinciden.';
      errEl.hidden = false; return;
    }
    btn.disabled = true; btn.textContent = 'Actualizando…';
    try {
      const res = await api('/api/auth/reset-password', {
        method: 'POST',
        body: JSON.stringify({ email, code, new_password: newPassword }),
      });
      $('#recoveryDialog').close();
      renderAuth('', 0, email);
      toast(res.message || 'Contraseña actualizada y cuenta desbloqueada.');
    } catch (error) {
      errEl.textContent = error.message;
      errEl.hidden = false;
    } finally {
      btn.disabled = false; btn.textContent = 'Cambiar contraseña';
    }
  });
  async function register(event) {
    event.preventDefault(); const form = new FormData(event.currentTarget);
    const password = String(form.get('password'));
    const passwordConfirm = String(form.get('password_confirm'));
    const vaultPhrase = String(form.get('vault_key'));
    const vaultPhraseConfirm = String(form.get('vault_key_confirm'));
    if (password.length < 12) return renderAuth('La contraseña debe tener al menos 12 caracteres.');
    if (password !== passwordConfirm) return renderAuth('Las contraseñas de cuenta no coinciden.');
    if (vaultPhrase.length < 8) return renderAuth('La frase de cifrado debe tener al menos 8 caracteres.');
    if (vaultPhrase !== vaultPhraseConfirm) return renderAuth('Las frases de cifrado no coinciden.');
    try {
      const result = await api('/api/auth/register', { method: 'POST', body: JSON.stringify({ name: form.get('name'), email: form.get('email'), password, vault_key: vaultPhrase }) });
      saveSessionToken(result.token); user = result;
      vaultKey = await importVaultKey(result.vault_key_b64);
      if (!vaultKey) throw new Error('No se recibió la clave de cifrado de la sesión.');
      items = [];
      showDashboard();
    } catch (error) {
      saveSessionToken(''); user = null; vaultKey = null;
      renderAuth(error.message);
    }
  }
  async function openDashboard() {
    try {
      if (!vaultKey) throw new Error('No se recibió la clave de cifrado de la sesión.');
      const encryptedItems = await api('/api/items');
      items = await Promise.all(encryptedItems.map(async item => {
        try {
          return { ...item, payload: await decryptPayload(item), decryptError: false };
        } catch {
          return { ...item, payload: null, decryptError: true };
        }
      }));
      showDashboard();
    } catch (error) {
      renderAuth(error.message);
      saveSessionToken(''); user = null; vaultKey = null;
    }
  }
  function updateVaultBadge() {
    const badge = $('#vaultStatusBadge');
    if (!badge) return;
    badge.classList.remove('locked');
    badge.innerHTML = '<span>◈</span> CIFRADO ACTIVO';
    badge.title = 'Bóveda descifrada en este dispositivo';
    $('#welcomeCopy').textContent = 'Tus notas y accesos, guardados de forma privada.';
  }
  function showDashboard() {
    authView.hidden = true; dashboard.hidden = false; $('#headerActions').hidden = false;
    const name = user?.name || user?.email || 'Mi espacio'; $('#welcomeTitle').textContent = `Hola, ${name.split(' ')[0]}.`;
    $('#footerEmail').textContent = user?.email || '';
    const nativeSettings = window.ZeroXCrypNative ? '<button class="icon-button" id="serverSettings" title="Cambiar servidor" aria-label="Cambiar servidor">⚙</button>' : '';
    $('#headerActions').innerHTML = `${nativeSettings}<button type="button" id="openProfile" class="user-chip-btn" title="Perfil, sesión y tokens Android"><span class="avatar">${escapeHtml(name.trim().slice(0, 1).toUpperCase())}</span><span>${escapeHtml(user?.email || '')}</span></button><button class="icon-button" id="logout" title="Cerrar sesión" aria-label="Cerrar sesión">↪</button>`;
    $('#logout').addEventListener('click', logout);
    $('#openProfile').addEventListener('click', openProfile);
    $('#serverSettings')?.addEventListener('click', () => window.ZeroXCrypNative.openServerSettings());
    renderItems();
  }
  function logout() {
    saveSessionToken(''); user = null; vaultKey = null; items = []; section = 'notes'; sortMode = 'custom'; openMenuId = null; draggedId = null; editing = null; detailItem = null;
    if ($('#sortSelect')) $('#sortSelect').value = 'custom';
    if ($('#editorDialog').open) $('#editorDialog').close();
    if ($('#detailDialog').open) $('#detailDialog').close();
    if ($('#profileDialog').open) $('#profileDialog').close();
    $('#search').value = '';
    document.querySelectorAll('.section-tab').forEach(tab => tab.classList.toggle('active', tab.dataset.section === 'notes'));
    $('#newItemLabel').textContent = 'Nueva nota';
    dashboard.hidden = true; authView.hidden = false; $('#headerActions').hidden = true; setAuthMode('login');
  }
  document.querySelectorAll('.section-tab').forEach(button => button.addEventListener('click', () => {
    section = button.dataset.section; openMenuId = null; document.querySelectorAll('.section-tab').forEach(tab => tab.classList.toggle('active', tab === button));
    $('#newItemLabel').textContent = section === 'notes' ? 'Nueva nota' : 'Nuevo acceso'; renderItems();
  }));
  $('#newItem').addEventListener('click', () => { openMenuId = null; openEditor(null); });
  $('#search').addEventListener('input', () => { openMenuId = null; renderItems(); });
  $('#sortSelect').addEventListener('change', event => { sortMode = event.target.value; openMenuId = null; renderItems(); });
  document.addEventListener('click', event => {
    if (openMenuId && !event.target.closest('.card-menu-wrap')) {
      openMenuId = null;
      renderItems();
    }
  });
  document.addEventListener('keydown', event => {
    if (event.key === 'Escape' && openMenuId) {
      openMenuId = null;
      renderItems();
    }
  });
  function currentItems() { return items.filter(item => item.item_type === (section === 'notes' ? 'note' : 'access')); }
  function sortedSectionItems() {
    const list = [...currentItems()];
    if (sortMode === 'newest') return list.sort((a, b) => new Date(b.updated_at) - new Date(a.updated_at));
    if (sortMode === 'oldest') return list.sort((a, b) => new Date(a.updated_at) - new Date(b.updated_at));
    if (sortMode === 'az') {
      return list.sort((a, b) => {
        const aLocked = Boolean(a.decryptError || !a.payload);
        const bLocked = Boolean(b.decryptError || !b.payload);
        if (aLocked !== bLocked) return aLocked ? 1 : -1;
        const aTitle = String(a.payload?.title || '').trim();
        const bTitle = String(b.payload?.title || '').trim();
        return aTitle.localeCompare(bTitle, 'es', { sensitivity: 'base' });
      });
    }
    return list;
  }
  function closeOpenMenuInPlace() {
    if (!openMenuId) return;
    openMenuId = null;
    document.querySelectorAll('.item-card.menu-open').forEach(el => el.classList.remove('menu-open'));
    document.querySelectorAll('.card-dropdown').forEach(el => el.remove());
    document.querySelectorAll('.item-menu[aria-expanded="true"]').forEach(el => el.setAttribute('aria-expanded', 'false'));
  }
  async function persistSectionOrder(orderedIds) {
    const kind = section === 'notes' ? 'note' : 'access';
    const prevItems = items.map(item => ({ ...item }));
    const prevSortMode = sortMode;
    const byId = new Map(items.map(item => [item.id, item]));
    const reorderedSection = orderedIds.map((id, idx) => {
      const entry = byId.get(id);
      return entry ? { ...entry, sort_order: idx } : null;
    }).filter(Boolean);
    const otherItems = items.filter(item => item.item_type !== kind);
    items = [...reorderedSection, ...otherItems];
    sortMode = 'custom';
    $('#sortSelect').value = 'custom';
    renderItems();
    try {
      await api('/api/items/reorder', { method: 'PUT', body: JSON.stringify({ kind, ids: orderedIds }) });
    } catch (error) {
      items = prevItems;
      sortMode = prevSortMode;
      $('#sortSelect').value = prevSortMode;
      renderItems();
      toast(error.message || 'No se pudo guardar el orden.', true);
    }
  }
  async function reorderDraggedToTarget(sourceId, targetId) {
    if (!sourceId || !targetId || sourceId === targetId) return;
    const orderedIds = sortedSectionItems().map(entry => entry.id);
    const fromIdx = orderedIds.indexOf(sourceId);
    const toIdx = orderedIds.indexOf(targetId);
    if (fromIdx === -1 || toIdx === -1) return;
    orderedIds.splice(fromIdx, 1);
    orderedIds.splice(toIdx, 0, sourceId);
    await persistSectionOrder(orderedIds);
  }
  async function moveItem(itemId, delta) {
    const orderedIds = sortedSectionItems().map(item => item.id);
    const index = orderedIds.indexOf(itemId);
    const target = index + delta;
    if (index === -1 || target < 0 || target >= orderedIds.length) return;
    [orderedIds[index], orderedIds[target]] = [orderedIds[target], orderedIds[index]];
    openMenuId = null;
    await persistSectionOrder(orderedIds);
  }
  async function copyText(value, successMsg) {
    try {
      await navigator.clipboard.writeText(value || '');
      toast(successMsg);
    } catch {
      toast('No se pudo copiar en este navegador.', true);
    }
  }
  function cardMenuHtml(item, index, total, canMove) {
    const isOpen = openMenuId === item.id;
    const locked = Boolean(item.decryptError || !item.payload);
    let actions = '';
    if (!locked) {
      actions += `<button type="button" class="card-dropdown-item" data-action="open">◈ Abrir</button>`;
      actions += `<button type="button" class="card-dropdown-item" data-action="edit">✎ Editar</button>`;
      if (item.item_type === 'access') {
        actions += `<button type="button" class="card-dropdown-item" data-action="copy-password">🔑 Copiar contraseña</button>`;
        if (item.payload.url) actions += `<button type="button" class="card-dropdown-item" data-action="copy-url">🔗 Copiar URL</button>`;
      } else {
        actions += `<button type="button" class="card-dropdown-item" data-action="copy-body">📋 Copiar contenido</button>`;
      }
      actions += `<div class="card-dropdown-sep"></div>`;
    }
    actions += `<button type="button" class="card-dropdown-item" data-action="move-up" ${!canMove || index === 0 ? 'disabled' : ''}>↑ Mover antes</button>`;
    actions += `<button type="button" class="card-dropdown-item" data-action="move-down" ${!canMove || index === total - 1 ? 'disabled' : ''}>↓ Mover después</button>`;
    actions += `<div class="card-dropdown-sep"></div>`;
    actions += `<button type="button" class="card-dropdown-item danger" data-action="delete">🗑 Eliminar</button>`;
    const handleHtml = canMove ? '<button type="button" class="drag-handle" aria-label="Arrastrar para reordenar" title="Arrastrar para reordenar">⋮⋮</button>' : '';
    return `<div class="card-top-actions">${handleHtml}<div class="card-menu-wrap"><button type="button" class="item-menu" aria-label="Acciones de tarjeta" aria-expanded="${isOpen}">···</button>${isOpen ? `<div class="card-dropdown" role="menu">${actions}</div>` : ''}</div></div>`;
  }
  function renderItems() {
    updateVaultBadge();
    $('#noteCount').textContent = items.filter(item => item.item_type === 'note').length;
    $('#accessCount').textContent = items.filter(item => item.item_type === 'access').length;
    const query = $('#search').value.trim().toLocaleLowerCase();
    const canReorder = !query;
    const selected = sortedSectionItems().filter(item => {
      if (!query) return true;
      if (item.decryptError || !item.payload) return false;
      return `${item.payload.title || ''} ${item.payload.body || ''} ${item.payload.url || ''} ${item.payload.username || ''}`.toLocaleLowerCase().includes(query);
    });
    const grid = $('#itemsGrid');
    if (!selected.length) {
      const emptyTitle = query ? 'No encontramos resultados' : (section === 'notes' ? 'Todavía no hay notas' : 'Todavía no hay accesos');
      const emptyCopy = query ? 'Prueba con otro término de búsqueda.' : (section === 'notes' ? 'Guarda ideas, datos o recordatorios en una tarjeta privada.' : 'Añade los sitios y cuentas que quieres tener a mano.');
      grid.innerHTML = `<div class="empty-state"><div><div class="empty-icon">${section === 'notes' ? '▤' : '⌘'}</div><h3>${emptyTitle}</h3><p>${emptyCopy}</p></div></div>`; return;
    }
    grid.innerHTML = selected.map((item, index) => {
      const menuHtml = cardMenuHtml(item, index, selected.length, canReorder);
      if (item.decryptError || !item.payload) return legacyLockedCard(item, menuHtml, canReorder);
      return section === 'notes' ? noteCard(item, menuHtml, canReorder) : accessCard(item, menuHtml, canReorder);
    }).join('');
    grid.querySelectorAll('[data-item]').forEach(card => {
      card.addEventListener('click', event => {
        if (Date.now() < suppressClickUntil) return;
        if (event.target.closest('.card-menu-wrap, .drag-handle')) return;
        const item = items.find(entry => entry.id === card.dataset.item);
        if (!item) return;
        if (item.decryptError || !item.payload) {
          toast('Este elemento fue cifrado con una clave anterior y no puede abrirse.', true);
          return;
        }
        if (item.item_type === 'note') openEditor(item); else openDetails(item);
      });
      if (canReorder) {
        card.addEventListener('dragstart', event => {
          if (event.target.closest('.card-menu-wrap')) {
            event.preventDefault();
            return;
          }
          draggedId = card.dataset.item;
          closeOpenMenuInPlace();
          card.classList.add('dragging');
          if (event.dataTransfer) {
            event.dataTransfer.effectAllowed = 'move';
            event.dataTransfer.setData('text/plain', draggedId);
          }
        });
        card.addEventListener('dragover', event => {
          const activeId = draggedId || event.dataTransfer?.getData('text/plain') || '';
          if (!activeId || activeId === card.dataset.item) return;
          event.preventDefault();
          if (event.dataTransfer) event.dataTransfer.dropEffect = 'move';
          grid.querySelectorAll('.item-card.drop-target').forEach(el => {
            if (el !== card) el.classList.remove('drop-target');
          });
          card.classList.add('drop-target');
        });
        card.addEventListener('dragleave', event => {
          if (!card.contains(event.relatedTarget)) card.classList.remove('drop-target');
        });
        card.addEventListener('drop', async event => {
          event.preventDefault();
          card.classList.remove('drop-target');
          const sourceId = draggedId || event.dataTransfer?.getData('text/plain') || '';
          const targetId = card.dataset.item;
          draggedId = null;
          suppressClickUntil = Date.now() + 250;
          grid.querySelectorAll('.item-card').forEach(el => el.classList.remove('dragging', 'drop-target'));
          await reorderDraggedToTarget(sourceId, targetId);
        });
        card.addEventListener('dragend', () => {
          draggedId = null;
          suppressClickUntil = Date.now() + 250;
          grid.querySelectorAll('.item-card').forEach(el => el.classList.remove('dragging', 'drop-target'));
        });

        // Clean touch drag support (immediate via .drag-handle, long-press elsewhere on card)
        const startTouchDrag = (touch) => {
          const rect = card.getBoundingClientRect();
          const ghost = card.cloneNode(true);
          ghost.classList.remove('menu-open', 'drop-target');
          ghost.classList.add('touch-drag-ghost');
          ghost.querySelectorAll('.card-dropdown').forEach(el => el.remove());
          ghost.style.width = `${rect.width}px`;
          ghost.style.height = `${rect.height}px`;
          ghost.style.left = `${rect.left}px`;
          ghost.style.top = `${rect.top}px`;
          document.body.appendChild(ghost);
          closeOpenMenuInPlace();
          card.classList.add('dragging');
          navigator.vibrate?.(20);
          touchDrag.active = true;
          touchDrag.ghost = ghost;
          touchDrag.offsetX = touch.clientX - rect.left;
          touchDrag.offsetY = touch.clientY - rect.top;
          touchDrag.targetId = null;
        };
        const cleanupTouchDrag = () => {
          if (!touchDrag) return;
          clearTimeout(touchDrag.timer);
          touchDrag.ghost?.remove();
          grid.querySelectorAll('.item-card').forEach(el => el.classList.remove('dragging', 'drop-target'));
          touchDrag = null;
        };
        card.addEventListener('touchstart', event => {
          if (event.touches.length !== 1 || event.target.closest('.card-menu-wrap')) return;
          const touch = event.touches[0];
          const fromHandle = Boolean(event.target.closest('.drag-handle'));
          cleanupTouchDrag();
          touchDrag = {
            sourceId: card.dataset.item,
            startX: touch.clientX,
            startY: touch.clientY,
            offsetX: 0,
            offsetY: 0,
            active: false,
            ghost: null,
            targetId: null,
            timer: null,
          };
          if (fromHandle) {
            startTouchDrag(touch);
          } else {
            touchDrag.timer = setTimeout(() => {
              if (touchDrag && !touchDrag.active && touchDrag.sourceId === card.dataset.item) {
                startTouchDrag(touch);
              }
            }, 280);
          }
        }, { passive: true });
        card.addEventListener('touchmove', event => {
          if (!touchDrag || event.touches.length !== 1) return;
          const touch = event.touches[0];
          if (!touchDrag.active) {
            const dx = Math.abs(touch.clientX - touchDrag.startX);
            const dy = Math.abs(touch.clientY - touchDrag.startY);
            if (dx > 10 || dy > 10) {
              cleanupTouchDrag();
            }
            return;
          }
          event.preventDefault();
          if (touchDrag.ghost) {
            touchDrag.ghost.style.left = `${touch.clientX - touchDrag.offsetX}px`;
            touchDrag.ghost.style.top = `${touch.clientY - touchDrag.offsetY}px`;
          }
          const elUnder = document.elementFromPoint(touch.clientX, touch.clientY);
          const targetCard = elUnder?.closest('#itemsGrid .item-card');
          grid.querySelectorAll('.item-card.drop-target').forEach(el => {
            if (el !== targetCard) el.classList.remove('drop-target');
          });
          if (targetCard && targetCard.dataset.item !== touchDrag.sourceId) {
            targetCard.classList.add('drop-target');
            touchDrag.targetId = targetCard.dataset.item;
          } else {
            touchDrag.targetId = null;
          }
        }, { passive: false });
        card.addEventListener('touchend', async () => {
          if (!touchDrag) return;
          const wasActive = touchDrag.active;
          const sourceId = touchDrag.sourceId;
          const targetId = touchDrag.targetId;
          cleanupTouchDrag();
          if (wasActive) {
            suppressClickUntil = Date.now() + 300;
            await reorderDraggedToTarget(sourceId, targetId);
          }
        });
        card.addEventListener('touchcancel', cleanupTouchDrag);
      }
    });
    grid.querySelectorAll('.item-menu').forEach(button => button.addEventListener('click', event => {
      event.stopPropagation();
      const id = button.closest('[data-item]').dataset.item;
      openMenuId = openMenuId === id ? null : id;
      renderItems();
    }));
    grid.querySelectorAll('[data-action]').forEach(button => button.addEventListener('click', async event => {
      event.stopPropagation();
      const action = button.dataset.action;
      const item = items.find(entry => entry.id === button.closest('[data-item]').dataset.item);
      if (!item) return;
      openMenuId = null;
      if (action === 'open') {
        renderItems();
        if (item.item_type === 'note') openEditor(item); else openDetails(item);
      } else if (action === 'edit') {
        renderItems();
        openEditor(item);
      } else if (action === 'copy-password') {
        renderItems();
        await copyText(item.payload?.password || '', 'Contraseña copiada.');
      } else if (action === 'copy-url') {
        renderItems();
        await copyText(item.payload?.url || '', 'URL copiada.');
      } else if (action === 'copy-body') {
        renderItems();
        await copyText(item.payload?.body || '', 'Contenido copiado.');
      } else if (action === 'move-up') {
        await moveItem(item.id, -1);
      } else if (action === 'move-down') {
        await moveItem(item.id, 1);
      } else if (action === 'delete') {
        renderItems();
        await deleteItem(item);
      }
    }));
  }
  function legacyLockedCard(item, menuHtml, canReorder) {
    const date = formatDate(item.updated_at);
    const openClass = openMenuId === item.id ? ' menu-open' : '';
    if (item.item_type === 'note') {
      return `<article class="item-card note-card locked-card${openClass}" draggable="${canReorder}" data-item="${item.id}" style="--item-color:${safeColor(item.card_color)}"><div class="note-top"><span class="note-glyph">▤ &nbsp;NOTA</span>${menuHtml}</div><h3>Cifrado con clave anterior</h3><p class="note-excerpt locked-hint">Este elemento se cifró manualmente antes del cambio de clave.</p><div class="item-date">${escapeHtml(date)}</div></article>`;
    }
    return `<article class="item-card access-card locked-card${openClass}" draggable="${canReorder}" data-item="${item.id}" style="--item-color:${safeColor(item.card_color)}"><div class="access-top"><span class="favicon locked-favicon">🔒</span><div class="access-heading"><h3>Cifrado con clave anterior</h3><span class="domain">No descifrable con la clave actual</span></div>${menuHtml}</div><div class="access-user"><span>ESTADO</span><strong>Cifrado con clave anterior · ${escapeHtml(date)}</strong></div></article>`;
  }
  function noteCard(item, menuHtml, canReorder) {
    const p = item.payload; const body = (p.body || '').trim(); const date = formatDate(item.updated_at);
    const openClass = openMenuId === item.id ? ' menu-open' : '';
    return `<article class="item-card note-card${openClass}" draggable="${canReorder}" data-item="${item.id}" style="--item-color:${safeColor(item.card_color)}"><div class="note-top"><span class="note-glyph">▤ &nbsp;NOTA</span>${menuHtml}</div><h3>${escapeHtml(p.title || 'Sin título')}</h3><p class="note-excerpt">${escapeHtml(body || 'Nota vacía')}</p><div class="item-date">${escapeHtml(date)}</div></article>`;
  }
  function parseUrl(value) {
    const clean = String(value || '').trim();
    if (!clean || /\s/.test(clean)) return null;
    const hasScheme = /^[a-zA-Z][a-zA-Z0-9+.-]*:\/\//.test(clean);
    if (!hasScheme && !clean.includes('.') && !/^localhost(:\d+)?(\/|$)/i.test(clean)) return null;
    try {
      const url = new URL(hasScheme ? clean : `https://${clean}`);
      if (!['http:', 'https:'].includes(url.protocol)) return null;
      return url;
    } catch { return null; }
  }
  function accessCard(item, menuHtml, canReorder) {
    const p = item.payload, parsed = parseUrl(p.url || ''), domain = parsed?.hostname || (p.url || 'Acceso privado');
    const favicon = parsed ? `https://www.google.com/s2/favicons?domain=${encodeURIComponent(parsed.hostname)}&sz=64` : '';
    const icon = favicon ? `<img src="${favicon}" alt="" draggable="false" onerror="this.remove()" />` : '';
    const openClass = openMenuId === item.id ? ' menu-open' : '';
    return `<article class="item-card access-card${openClass}" draggable="${canReorder}" data-item="${item.id}" style="--item-color:${safeColor(item.card_color)}"><div class="access-top"><span class="favicon">${icon}${escapeHtml((domain[0] || 'Z').toUpperCase())}</span><div class="access-heading"><h3>${escapeHtml(p.title || domain)}</h3><span class="domain">${escapeHtml(domain)}</span></div>${menuHtml}</div><div class="access-user"><span>USUARIO</span><strong>${escapeHtml(p.username || 'Sin usuario')}</strong></div></article>`;
  }
  function safeColor(color) { return COLORS.includes(String(color).toUpperCase()) ? String(color).toUpperCase() : COLORS[0]; }
  function formatDate(value) { const date = value ? new Date(value) : new Date(); return new Intl.DateTimeFormat('es-MX', { day: '2-digit', month: 'short', year: 'numeric' }).format(date); }
  function colorPicker(color) {
    return `<div class="color-row">${COLORS.map(value => `<button type="button" class="color-choice ${safeColor(color) === value ? 'selected' : ''}" data-color="${value}" aria-label="Color ${value}"></button>`).join('')}</div>`;
  }
  function openEditor(item) {
    if (!vaultKey || item?.decryptError) return;
    editing = item; const isNote = item ? item.item_type === 'note' : section === 'notes'; const p = item?.payload || {};
    $('#editorTitle').textContent = item ? (isNote ? 'Editar nota' : 'Editar acceso') : (isNote ? 'Nueva nota' : 'Nuevo acceso');
    $('#editorDialog .eyebrow').textContent = item ? (isNote ? 'TU NOTA' : 'TU ACCESO') : (isNote ? 'NUEVA NOTA' : 'NUEVO ACCESO');
    $('#deleteItem').hidden = !item; $('#deleteItem').onclick = () => deleteItem(item);
    $('#editorError').hidden = true;
    $('#editorFields').innerHTML = isNote ? `<label class="field">TÍTULO<input name="title" maxlength="120" required placeholder="Ponle un título" value="${escapeHtml(p.title || '')}" /></label><label class="field">NOTA<textarea name="body" maxlength="20000" placeholder="Escribe aquí…">${escapeHtml(p.body || '')}</textarea></label><label class="field">COLOR DE TARJETA${colorPicker(item?.card_color || COLORS[0])}</label>` : `<label class="field">NOMBRE DEL ACCESO<input name="title" maxlength="120" required placeholder="Correo, banco, red social…" value="${escapeHtml(p.title || '')}" /></label><label class="field">URL O LUGAR<input name="url" maxlength="500" placeholder="https://ejemplo.com" value="${escapeHtml(p.url || '')}" /></label><div id="iconSuggestion" class="icon-suggestion"></div><label class="field">USUARIO<input name="username" maxlength="254" autocomplete="username" placeholder="Tu usuario o correo" value="${escapeHtml(p.username || '')}" /></label><label class="field">CONTRASEÑA<input name="password" type="password" maxlength="2000" autocomplete="new-password" placeholder="Tu contraseña" value="${escapeHtml(p.password || '')}" /></label><label class="field">COLOR DE TARJETA${colorPicker(item?.card_color || COLORS[0])}</label>`;
    $('#editorFields').querySelectorAll('.color-choice').forEach(button => button.addEventListener('click', () => {
      $('#editorFields').querySelectorAll('.color-choice').forEach(choice => choice.classList.toggle('selected', choice === button));
    }));
    const urlInput = $('#editorFields [name="url"]'); if (urlInput) { urlInput.addEventListener('input', updateIconSuggestion); updateIconSuggestion(); }
    $('#editorDialog').showModal();
  }
  function updateIconSuggestion() {
    const target = $('#iconSuggestion'), parsed = parseUrl($('#editorFields [name="url"]')?.value || '');
    if (!target) return; if (!parsed) { target.textContent = 'Al escribir una URL, mostraremos su icono automáticamente.'; return; }
    const src = `https://www.google.com/s2/favicons?domain=${encodeURIComponent(parsed.hostname)}&sz=64`;
    target.innerHTML = `<img src="${src}" alt="" onerror="this.remove()" /><span>Icono sugerido para ${escapeHtml(parsed.hostname)}</span>`;
  }
  $('#editorForm').addEventListener('submit', async event => {
    event.preventDefault(); const form = new FormData(event.currentTarget), isNote = (editing?.item_type || (section === 'notes' ? 'note' : 'access')) === 'note';
    const selectedColor = $('#editorFields .color-choice.selected')?.dataset.color || COLORS[0];
    const payload = isNote ? { title: String(form.get('title')).trim(), body: String(form.get('body') || '') } : { title: String(form.get('title')).trim(), url: String(form.get('url') || '').trim(), username: String(form.get('username') || '').trim(), password: String(form.get('password') || '') };
    if (!payload.title) return showEditorError('Escribe un título para guardar el registro.');
    try {
      const id = editing?.id || randomId(); const encrypted = await encryptPayload(payload);
      const body = { id, item_type: isNote ? 'note' : 'access', card_color: selectedColor, ...encrypted };
      if (editing) await api(`/api/items/${id}`, { method: 'PUT', body: JSON.stringify(body) });
      else await api('/api/items', { method: 'POST', body: JSON.stringify(body) });
      const local = { ...body, payload, created_at: editing?.created_at || new Date().toISOString(), updated_at: new Date().toISOString() };
      if (editing) items = items.map(item => item.id === id ? local : item); else items.unshift(local);
      $('#editorDialog').close(); renderItems(); toast(editing ? 'Cambios guardados.' : (isNote ? 'Nota cifrada y guardada.' : 'Acceso cifrado y guardado.'));
    } catch (error) { showEditorError(error.message); }
  });
  function showEditorError(message) { const error = $('#editorError'); error.textContent = message; error.hidden = false; }
  $('#cancelEdit').addEventListener('click', () => $('#editorDialog').close());
  $('#closeEditor').addEventListener('click', () => $('#editorDialog').close());
  async function deleteItem(item) {
    const title = item.payload?.title || (item.decryptError ? 'este elemento cifrado con clave anterior' : 'este registro');
    if (!confirm(`¿Eliminar “${title}”?`)) return;
    try { await api(`/api/items/${item.id}`, { method: 'DELETE' }); items = items.filter(entry => entry.id !== item.id); $('#editorDialog').close(); $('#detailDialog').close(); renderItems(); toast('Registro eliminado.'); }
    catch (error) {
      if ($('#editorDialog').open) showEditorError(error.message);
      else toast(error.message, true);
    }
  }
  async function openDetails(item) {
    if (!vaultKey || item?.decryptError) return;
    detailItem = item; const p = item.payload, parsed = parseUrl(p.url || '');
    $('#detailTitle').textContent = p.title || parsed?.hostname || 'Acceso';
    $('#detailBody').innerHTML = `<div class="detail-line"><span class="detail-label">URL O LUGAR</span><div class="detail-value">${parsed ? `<a href="${escapeHtml(parsed.href)}" target="_blank" rel="noopener noreferrer">${escapeHtml(p.url)}</a>` : escapeHtml(p.url || 'Sin URL')}</div></div><div class="detail-line"><span class="detail-label">FECHA DE INGRESO</span><div class="detail-value">${escapeHtml(formatDate(item.created_at))}</div></div><div class="detail-line"><span class="detail-label">USUARIO</span><div class="detail-value">${escapeHtml(p.username || 'Sin usuario')}</div></div><div class="detail-line"><span class="detail-label">CONTRASEÑA</span><div class="password-detail"><span class="detail-value" id="passwordText">••••••••••••</span><button type="button" class="detail-mini" id="togglePassword" aria-label="Mostrar contraseña">◉ Ver</button></div></div>`;
    $('#detailDialog').showModal();
    let passwordVisible = false;
    $('#togglePassword').addEventListener('click', event => { passwordVisible = !passwordVisible; $('#passwordText').textContent = passwordVisible ? (p.password || 'Sin contraseña') : '••••••••••••'; event.currentTarget.textContent = passwordVisible ? '⊘ Ocultar' : '◉ Ver'; });
  }
  $('#closeDetail').addEventListener('click', () => $('#detailDialog').close());
  $('#editFromDetail').addEventListener('click', () => { const item = detailItem; $('#detailDialog').close(); section = item.item_type === 'note' ? 'notes' : 'accesses'; openEditor(item); });
  $('#copyPassword').addEventListener('click', async () => {
    if (!detailItem) return;
    try { await navigator.clipboard.writeText(detailItem.payload.password || ''); toast('Contraseña copiada.'); }
    catch { toast('No se pudo copiar en este navegador.', true); }
  });
  function updateProfileSessionUI(profile) {
    const never = Boolean(profile?.session_never_expires || Number(profile?.session_days) === 0);
    const configured = Boolean(profile?.session_days_configured);
    const days = never ? 0 : Math.max(1, Number(profile?.session_days || 1));
    const statusEl = $('#profileSessionStatus');
    if (statusEl) {
      if (never) statusEl.textContent = configured ? 'Estado actual: Sin vencimiento (configurado)' : 'Estado actual: Sin vencimiento';
      else if (!configured) statusEl.textContent = `Estado actual: ${days} ${days === 1 ? 'día' : 'días'} (predeterminado en web)`;
      else statusEl.textContent = `Estado actual: ${days} ${days === 1 ? 'día' : 'días'} (configurado)`;
    }
    const neverCheck = $('#profileNeverExpires');
    const daysInput = $('#profileSessionDays');
    if (neverCheck) neverCheck.checked = never;
    if (daysInput) {
      daysInput.value = String(days);
      daysInput.disabled = never;
    }
  }
  $('#profileNeverExpires')?.addEventListener('change', event => {
    const daysInput = $('#profileSessionDays');
    if (!daysInput) return;
    if (event.currentTarget.checked) {
      daysInput.value = '0';
      daysInput.disabled = true;
    } else {
      daysInput.disabled = false;
      if (Number(daysInput.value) <= 0) daysInput.value = '1';
    }
  });
  $('#profileSessionDays')?.addEventListener('input', event => {
    const neverCheck = $('#profileNeverExpires');
    if (neverCheck) neverCheck.checked = event.currentTarget.value.trim() === '0';
  });
  async function openProfile() {
    $('#profileError').hidden = true;
    $('#profileName').value = user?.name || '';
    updateProfileSessionUI(user);
    $('#profileDialog').showModal();
    try {
      const profile = await api('/api/profile');
      user = { ...user, ...profile };
      $('#profileName').value = profile.name || '';
      updateProfileSessionUI(user);
    } catch (error) {
      $('#profileError').textContent = error.message;
      $('#profileError').hidden = false;
    }
  }
  $('#closeProfile').addEventListener('click', () => $('#profileDialog').close());
  $('#profileForm').addEventListener('submit', async event => {
    event.preventDefault();
    $('#profileError').hidden = true;
    const name = $('#profileName').value.trim();
    const neverChecked = Boolean($('#profileNeverExpires')?.checked);
    const sessionDays = neverChecked ? 0 : Number.parseInt($('#profileSessionDays').value, 10);
    if (!name) {
      $('#profileError').textContent = 'El nombre no puede estar vacío.';
      $('#profileError').hidden = false;
      return;
    }
    if (!Number.isInteger(sessionDays) || sessionDays < 0 || sessionDays > 90) {
      $('#profileError').textContent = 'Usa 0 para sin vencimiento o un número entre 1 y 90 días.';
      $('#profileError').hidden = false;
      return;
    }
    try {
      const updated = await api('/api/profile', {
        method: 'PATCH',
        body: JSON.stringify({ name, session_days: sessionDays }),
      });
      if (updated.token) saveSessionToken(updated.token);
      user = { ...user, ...updated };
      updateProfileSessionUI(user);
      $('#welcomeTitle').textContent = `Hola, ${(user.name || user.email || 'Mi espacio').split(' ')[0]}.`;
      toast(sessionDays === 0 ? 'Perfil actualizado · Sesión sin vencimiento.' : `Perfil actualizado · Sesión de ${sessionDays} ${sessionDays === 1 ? 'día' : 'días'}.`);
    } catch (error) {
      $('#profileError').textContent = error.message;
      $('#profileError').hidden = false;
    }
  });
  async function restoreSession() {
    const saved = loadSessionToken();
    if (!saved) {
      renderAuth();
      return;
    }
    token = saved;
    try {
      user = await api('/api/auth/me');
      vaultKey = await importVaultKey(user.vault_key_b64);
      await openDashboard();
    } catch {
      saveSessionToken('');
      user = null;
      vaultKey = null;
      renderAuth();
    }
  }
  if (!window.isSecureContext || !crypto.subtle) {
    $('#authContent').innerHTML = '<h2>Se requiere conexión segura.</h2><p class="auth-sub">Abre ZeroXCryp desde una dirección HTTPS. El navegador bloquea el cifrado en una conexión insegura.</p>';
  } else restoreSession();
})();
