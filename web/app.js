(() => {
  'use strict';
  const KDF_ITERATIONS = 600000;
  const COLORS = ['#3977F6', '#9C67F5', '#13B889', '#F05D70', '#E7A83E', '#23A8C6'];
  const $ = (selector, root = document) => root.querySelector(selector);
  const authView = $('#authView'), authContent = $('#authContent'), dashboard = $('#dashboard');
  let authMode = 'login', token = '', user = null, vaultKey = null, items = [], section = 'notes', editing = null, detailItem = null;

  function bytesToB64(bytes) {
    let binary = ''; bytes.forEach(value => binary += String.fromCharCode(value)); return btoa(binary);
  }
  function b64ToBytes(value) { return Uint8Array.from(atob(value), char => char.charCodeAt(0)); }
  function bytesToHex(bytes) { return Array.from(bytes, value => value.toString(16).padStart(2, '0')).join(''); }
  function hexToBytes(value) { return Uint8Array.from(value.match(/.{2}/g) || [], part => parseInt(part, 16)); }
  function randomId() {
    if (crypto.randomUUID) return crypto.randomUUID();
    return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, c => { const r = crypto.getRandomValues(new Uint8Array(1))[0] & 15; return (c === 'x' ? r : (r & 3 | 8)).toString(16); });
  }
  async function deriveVaultKey(secret, saltHex) {
    const material = await crypto.subtle.importKey('raw', new TextEncoder().encode(secret), 'PBKDF2', false, ['deriveKey']);
    return crypto.subtle.deriveKey({ name: 'PBKDF2', salt: hexToBytes(saltHex), iterations: KDF_ITERATIONS, hash: 'SHA-256' }, material, { name: 'AES-GCM', length: 256 }, false, ['encrypt', 'decrypt']);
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
      const detail = Array.isArray(result.detail)
        ? result.detail.map(entry => entry?.msg || '').filter(Boolean).join(' ')
        : result.detail;
      throw new Error(detail || 'No se pudo conectar con ZeroXCryp.');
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
  function isDecryptError(error) {
    const info = `${error?.name || ''} ${error?.message || ''}`;
    return error?.name === 'OperationError' || /cifrado|operation|decrypt/i.test(info) || !error?.message;
  }
  function setAuthMode(mode) {
    if (!window.isSecureContext || !crypto.subtle) return;
    authMode = mode;
    document.querySelectorAll('.auth-tab').forEach(button => button.classList.toggle('active', button.dataset.auth === mode));
    renderAuth();
  }
  document.querySelectorAll('.auth-tab').forEach(button => button.addEventListener('click', () => setAuthMode(button.dataset.auth)));
  function authField(label, name, type, placeholder, hint = '') {
    return `<label class="field">${label}<input name="${name}" type="${type}" placeholder="${placeholder}" required autocomplete="${type === 'password' ? 'new-password' : name === 'email' ? 'email' : 'name'}" />${hint ? `<small>${hint}</small>` : ''}</label>`;
  }
  function renderAuth(error = '') {
    authContent.innerHTML = authMode === 'login' ? `
      <h2>Qué bueno verte.</h2><p class="auth-sub">Entra a tu espacio personal para ver tus notas y accesos.</p>
      <form id="loginForm">${authField('CORREO ELECTRÓNICO', 'email', 'email', 'tu@correo.com')}${authField('CONTRASEÑA DE CUENTA', 'password', 'password', 'Tu contraseña de cuenta')}${authField('CLAVE DE CIFRADO', 'vault_key', 'password', 'Tu clave privada de cifrado', 'Se usa en este dispositivo para abrir tus notas y accesos.')}
      <p class="auth-error" ${error ? '' : 'hidden'}>${escapeHtml(error)}</p><button class="button button-primary auth-submit" type="submit">Entrar a mi espacio&nbsp; →</button></form><p class="auth-foot">La clave de cifrado no se envía al servidor. Si la olvidas, tus datos cifrados no se pueden recuperar.</p>` : `
      <h2>Crea tu espacio.</h2><p class="auth-sub">Tu cuenta inicia sesión. Tu clave de cifrado protege cada nota y acceso.</p>
      <form id="registerForm">${authField('NOMBRE', 'name', 'text', 'Cómo te llamas')}${authField('CORREO ELECTRÓNICO', 'email', 'email', 'tu@correo.com')}${authField('CONTRASEÑA DE CUENTA', 'password', 'password', '12 caracteres o más')}${authField('CLAVE DE CIFRADO', 'vault_key', 'password', '12 caracteres o más', 'Guárdala con cuidado y usa una distinta a la contraseña de cuenta.')}
      <p class="auth-error" ${error ? '' : 'hidden'}>${escapeHtml(error)}</p><button class="button button-primary auth-submit" type="submit">Crear mi espacio&nbsp; →</button></form><p class="auth-foot">MySQL almacena un hash de tu contraseña y contenido cifrado. La clave de cifrado vive en tu dispositivo.</p>`;
    $('#loginForm')?.addEventListener('submit', login);
    $('#registerForm')?.addEventListener('submit', register);
  }
  async function login(event) {
    event.preventDefault(); const form = new FormData(event.currentTarget);
    try {
      const result = await api('/api/auth/login', { method: 'POST', body: JSON.stringify({ email: form.get('email'), password: form.get('password') }) });
      const derived = await deriveVaultKey(form.get('vault_key'), result.vault_salt);
      const verifier = JSON.parse(new TextDecoder().decode(await crypto.subtle.decrypt({ name: 'AES-GCM', iv: b64ToBytes(result.vault_check_nonce), tagLength: 128 }, derived, b64ToBytes(result.vault_check_ciphertext))));
      if (verifier.check !== 'zeroxcryp-vault-check-v1') throw new Error('La clave de cifrado no coincide con esta bóveda.');
      token = result.token; user = result; vaultKey = derived;
      await openDashboard();
    } catch (error) {
      renderAuth(isDecryptError(error) ? 'La clave de cifrado no coincide con esta bóveda.' : error.message);
    }
  }
  async function register(event) {
    event.preventDefault(); const form = new FormData(event.currentTarget); const password = String(form.get('password')); const secret = String(form.get('vault_key'));
    if (password.length < 12 || secret.length < 12) return renderAuth('La contraseña y la clave de cifrado deben tener al menos 12 caracteres.');
    if (password === secret) return renderAuth('Usa claves distintas para la cuenta y para cifrar la bóveda.');
    try {
      const salt = crypto.getRandomValues(new Uint8Array(16)); const saltHex = bytesToHex(salt);
      vaultKey = await deriveVaultKey(secret, saltHex);
      const verifier = await encryptPayload({ check: 'zeroxcryp-vault-check-v1' });
      const result = await api('/api/auth/register', { method: 'POST', body: JSON.stringify({ name: form.get('name'), email: form.get('email'), password, vault_salt: saltHex, vault_check_ciphertext: verifier.ciphertext, vault_check_nonce: verifier.nonce }) });
      token = result.token; user = result; items = [];
      showDashboard();
    } catch (error) { renderAuth(error.message); }
  }
  async function openDashboard() {
    try {
      const encryptedItems = await api('/api/items');
      const decrypted = await Promise.all(encryptedItems.map(async item => ({ ...item, payload: await decryptPayload(item) })));
      items = decrypted; showDashboard();
    } catch (error) {
      if (isDecryptError(error)) renderAuth('La clave de cifrado no coincide con esta bóveda.');
      else renderAuth(error.message);
      token = ''; user = null; vaultKey = null;
    }
  }
  function showDashboard() {
    authView.hidden = true; dashboard.hidden = false; $('#headerActions').hidden = false;
    const name = user?.name || user?.email || 'Mi espacio'; $('#welcomeTitle').textContent = `Hola, ${name.split(' ')[0]}.`;
    $('#footerEmail').textContent = user?.email || '';
    const nativeSettings = window.ZeroXCrypNative ? '<button class="icon-button" id="serverSettings" title="Cambiar servidor" aria-label="Cambiar servidor">⚙</button>' : '';
    $('#headerActions').innerHTML = `${nativeSettings}<div class="user-chip"><span class="avatar">${escapeHtml(name.trim().slice(0, 1).toUpperCase())}</span><span>${escapeHtml(user?.email || '')}</span></div><button class="icon-button" id="logout" title="Cerrar sesión" aria-label="Cerrar sesión">↪</button>`;
    $('#logout').addEventListener('click', logout);
    $('#serverSettings')?.addEventListener('click', () => window.ZeroXCrypNative.openServerSettings());
    renderItems();
  }
  function logout() {
    token = ''; user = null; vaultKey = null; items = []; section = 'notes'; editing = null; detailItem = null;
    $('#search').value = '';
    document.querySelectorAll('.section-tab').forEach(tab => tab.classList.toggle('active', tab.dataset.section === 'notes'));
    $('#newItemLabel').textContent = 'Nueva nota';
    dashboard.hidden = true; authView.hidden = false; $('#headerActions').hidden = true; setAuthMode('login');
  }
  document.querySelectorAll('.section-tab').forEach(button => button.addEventListener('click', () => {
    section = button.dataset.section; document.querySelectorAll('.section-tab').forEach(tab => tab.classList.toggle('active', tab === button));
    $('#newItemLabel').textContent = section === 'notes' ? 'Nueva nota' : 'Nuevo acceso'; renderItems();
  }));
  $('#newItem').addEventListener('click', () => openEditor(null));
  $('#search').addEventListener('input', renderItems);
  function currentItems() { return items.filter(item => item.item_type === (section === 'notes' ? 'note' : 'access')); }
  function renderItems() {
    $('#noteCount').textContent = items.filter(item => item.item_type === 'note').length;
    $('#accessCount').textContent = items.filter(item => item.item_type === 'access').length;
    const query = $('#search').value.trim().toLocaleLowerCase();
    const selected = currentItems().filter(item => `${item.payload.title || ''} ${item.payload.body || ''} ${item.payload.url || ''} ${item.payload.username || ''}`.toLocaleLowerCase().includes(query));
    const grid = $('#itemsGrid');
    if (!selected.length) {
      const emptyTitle = query ? 'No encontramos resultados' : (section === 'notes' ? 'Todavía no hay notas' : 'Todavía no hay accesos');
      const emptyCopy = query ? 'Prueba con otro término de búsqueda.' : (section === 'notes' ? 'Guarda ideas, datos o recordatorios en una tarjeta privada.' : 'Añade los sitios y cuentas que quieres tener a mano.');
      grid.innerHTML = `<div class="empty-state"><div><div class="empty-icon">${section === 'notes' ? '▤' : '⌘'}</div><h3>${emptyTitle}</h3><p>${emptyCopy}</p></div></div>`; return;
    }
    grid.innerHTML = selected.map(item => section === 'notes' ? noteCard(item) : accessCard(item)).join('');
    grid.querySelectorAll('[data-item]').forEach(card => card.addEventListener('click', event => {
      if (event.target.closest('.item-menu')) return;
      const item = items.find(entry => entry.id === card.dataset.item); if (item.item_type === 'note') openEditor(item); else openDetails(item);
    }));
    grid.querySelectorAll('.item-menu').forEach(button => button.addEventListener('click', event => { event.stopPropagation(); const item = items.find(entry => entry.id === button.closest('[data-item]').dataset.item); openEditor(item); }));
  }
  function noteCard(item) {
    const p = item.payload; const body = (p.body || '').trim(); const date = formatDate(item.updated_at);
    return `<article class="item-card note-card" data-item="${item.id}" style="--item-color:${safeColor(item.card_color)}"><div class="note-top"><span class="note-glyph">▤ &nbsp;NOTA</span><button class="item-menu" aria-label="Editar nota">···</button></div><h3>${escapeHtml(p.title || 'Sin título')}</h3><p class="note-excerpt">${escapeHtml(body || 'Nota vacía')}</p><div class="item-date">${escapeHtml(date)}</div></article>`;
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
  function accessCard(item) {
    const p = item.payload, parsed = parseUrl(p.url || ''), domain = parsed?.hostname || (p.url || 'Acceso privado');
    const favicon = parsed ? `https://www.google.com/s2/favicons?domain=${encodeURIComponent(parsed.hostname)}&sz=64` : '';
    const icon = favicon ? `<img src="${favicon}" alt="" onerror="this.remove()" />` : '';
    return `<article class="item-card access-card" data-item="${item.id}" style="--item-color:${safeColor(item.card_color)}"><div class="access-top"><span class="favicon">${icon}${escapeHtml((domain[0] || 'Z').toUpperCase())}</span><div class="access-heading"><h3>${escapeHtml(p.title || domain)}</h3><span class="domain">${escapeHtml(domain)}</span></div><button class="item-menu" aria-label="Editar acceso">···</button></div><div class="access-user"><span>USUARIO</span><strong>${escapeHtml(p.username || 'Sin usuario')}</strong></div></article>`;
  }
  function safeColor(color) { return COLORS.includes(String(color).toUpperCase()) ? String(color).toUpperCase() : COLORS[0]; }
  function formatDate(value) { const date = value ? new Date(value) : new Date(); return new Intl.DateTimeFormat('es-MX', { day: '2-digit', month: 'short', year: 'numeric' }).format(date); }
  function colorPicker(color) {
    return `<div class="color-row">${COLORS.map(value => `<button type="button" class="color-choice ${safeColor(color) === value ? 'selected' : ''}" data-color="${value}" aria-label="Color ${value}"></button>`).join('')}</div>`;
  }
  function openEditor(item) {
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
    if (!confirm(`¿Eliminar “${item.payload.title || 'este registro'}”?`)) return;
    try { await api(`/api/items/${item.id}`, { method: 'DELETE' }); items = items.filter(entry => entry.id !== item.id); $('#editorDialog').close(); $('#detailDialog').close(); renderItems(); toast('Registro eliminado.'); }
    catch (error) { showEditorError(error.message); }
  }
  async function openDetails(item) {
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
  if (!window.isSecureContext || !crypto.subtle) {
    $('#authContent').innerHTML = '<h2>Se requiere conexión segura.</h2><p class="auth-sub">Abre ZeroXCryp desde una dirección HTTPS. El navegador bloquea el cifrado en una conexión insegura.</p>';
  } else renderAuth();
})();
