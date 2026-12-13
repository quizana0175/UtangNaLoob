const API_BASE_URL = 'http://localhost:8080/api';

export const getAuthToken = () => localStorage.getItem('token');
export const setAuthToken = (token) => {
  if (token) localStorage.setItem('token', token);
  else localStorage.removeItem('token');
};

export const getRefreshToken = () => localStorage.getItem('refreshToken');
export const setRefreshToken = (token) => {
  if (token) localStorage.setItem('refreshToken', token);
  else localStorage.removeItem('refreshToken');
};

export const getStoredUser = () => {
  const userStr = localStorage.getItem('user');
  try {
    return userStr ? JSON.parse(userStr) : null;
  } catch (e) {
    return null;
  }
};

export const setStoredUser = (user) => {
  if (user) localStorage.setItem('user', JSON.stringify(user));
  else localStorage.removeItem('user');
};

export const removeAuth = () => {
  localStorage.removeItem('token');
  localStorage.removeItem('refreshToken');
  localStorage.removeItem('user');
};

export function resolveApiUrl(pathOrUrl) {
  if (!pathOrUrl) return '';
  if (pathOrUrl.startsWith('http://') || pathOrUrl.startsWith('https://') || pathOrUrl.startsWith('data:')) {
    return pathOrUrl;
  }
  const baseRoot = API_BASE_URL.replace(/\/api$/, '');
  return pathOrUrl.startsWith('/') ? `${baseRoot}${pathOrUrl}` : `${baseRoot}/${pathOrUrl}`;
}

export async function fetchAuthorizedDocumentUrl(pathOrUrl) {
  if (!pathOrUrl) return null;
  if (pathOrUrl.startsWith('http://') || pathOrUrl.startsWith('https://')) {
    return { url: pathOrUrl, isPdf: pathOrUrl.toLowerCase().includes('.pdf'), isBlob: false };
  }
  const token = getAuthToken();
  const fullUrl = resolveApiUrl(pathOrUrl);
  const res = await fetch(fullUrl, {
    headers: token ? { Authorization: `Bearer ${token}` } : {}
  });
  if (!res.ok) {
    throw new Error('Unable to load protected document');
  }
  const raw = await res.blob();
  // The backend adds ";charset=UTF-8" to every response, so compare the base type only.
  const baseType = (raw.type || '').split(';')[0].trim().toLowerCase();
  const isPdf = baseType === 'application/pdf' || pathOrUrl.toLowerCase().endsWith('.pdf');
  const blob = new Blob([raw], { type: isPdf ? 'application/pdf' : baseType });
  const objectUrl = URL.createObjectURL(blob);
  return { url: objectUrl, isPdf, isBlob: true };
}

async function tryRefreshAccessToken() {
  const rt = getRefreshToken();
  if (!rt) return null;
  try {
    const res = await fetch(`${API_BASE_URL}/auth/refresh`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ refreshToken: rt })
    });
    if (!res.ok) return null;
    const data = await res.json();
    if (data?.token) {
      setAuthToken(data.token);
      return data.token;
    }
    return null;
  } catch (e) {
    return null;
  }
}

export async function request(endpoint, options = {}, isRetry = false) {
  const token = getAuthToken();
  const isFormData = options.body instanceof FormData;
  const headers = {
    ...(isFormData ? {} : { 'Content-Type': 'application/json' }),
    ...(options.headers || {})
  };

  if (token) {
    headers['Authorization'] = `Bearer ${token}`;
  }

  let response;
  try {
    const { withPage, ...fetchOptions } = options;
    response = await fetch(`${API_BASE_URL}${endpoint}`, {
      ...fetchOptions,
      headers
    });
  } catch (networkError) {
    const error = new Error('Cannot reach the server. Check your connection and try again.');
    error.status = 0;
    throw error;
  }

  const data = await response.json().catch(() => null);

  if (response.ok && options.withPage) {
    // Paged list endpoints return the rows as the body and the totals in headers.
    const items = Array.isArray(data) ? data : [];
    return {
      items,
      total: Number(response.headers.get('X-Total-Count') ?? items.length),
      totalPages: Number(response.headers.get('X-Total-Pages') ?? 1),
      page: Number(response.headers.get('X-Page') ?? 0),
      size: Number(response.headers.get('X-Page-Size') ?? items.length)
    };
  }

  if (!response.ok) {
    // A 401 from the sign-in forms (wrong password, bad reset token) is not an expired session.
    const isAuthForm = ['/auth/login', '/auth/register', '/auth/refresh', '/auth/forgot-password', '/auth/reset-password']
      .some((p) => endpoint.startsWith(p));
    if (response.status === 401 && !isAuthForm) {
      if (!isRetry) {
        const newToken = await tryRefreshAccessToken();
        if (newToken) {
          return request(endpoint, options, true);
        }
      }
      removeAuth();
      window.dispatchEvent(new CustomEvent('auth:unauthorized', {
        detail: { message: data?.message || 'Your session has expired. Please sign in again.' }
      }));
    }
    const message = data?.message || data?.error || `Request failed with status ${response.status}`;
    const error = new Error(message);
    error.status = response.status;
    error.data = data;
    throw error;
  }

  return data;
}

// Authentication Endpoints
export const authApi = {
  login: (credentials) => request('/auth/login', {
    method: 'POST',
    body: JSON.stringify(credentials)
  }),
  register: (userData) => request('/auth/register', {
    method: 'POST',
    body: JSON.stringify(userData)
  }),
  logout: () => request('/auth/logout', {
    method: 'POST'
  }),
  getCurrentUser: () => request('/auth/me'),
  forgotPassword: (email) => request('/auth/forgot-password', {
    method: 'POST',
    body: JSON.stringify({ email })
  }),
  resetPassword: (payload) => request('/auth/reset-password', {
    method: 'POST',
    body: JSON.stringify(payload)
  }),
  changePassword: (payload) => request('/auth/change-password', {
    method: 'POST',
    body: JSON.stringify(payload)
  })
};

// User Profile Endpoints
export const userApi = {
  getProfile: () => request('/users/profile'),
  updateProfile: (data) => request('/users/profile', {
    method: 'PUT',
    body: JSON.stringify(data)
  }),
  changePassword: (data) => request('/users/change-password', {
    method: 'POST',
    body: JSON.stringify(data)
  })
};

// Borrower Lending & Repayment Endpoints
export const borrowerApi = {
  getDashboard: () => request('/borrower/dashboard'),
  uploadKycDocument: (file, docCategory) => {
    const formData = new FormData();
    formData.append('file', file);
    formData.append('docCategory', docCategory);
    return request('/borrower/kyc/upload', {
      method: 'POST',
      body: formData
    });
  },
  submitKyc: (kycData) => request('/borrower/kyc/submit', {
    method: 'POST',
    body: JSON.stringify(kycData)
  }),
  simulateLoan: (loanData) => request('/borrower/loans/simulate', {
    method: 'POST',
    body: JSON.stringify(loanData)
  }),
  requestLoan: (loanData) => request('/borrower/loans/request', {
    method: 'POST',
    body: JSON.stringify(loanData)
  }),
  getMyLoans: () => request('/borrower/loans'),
  createCheckoutSession: (paymentData) => request('/borrower/payments/checkout-session', {
    method: 'POST',
    body: JSON.stringify(paymentData)
  }),
  getPaymentHistory: () => request('/borrower/loans/payments'),
  getConfig: () => request('/borrower/config'),
  getAlerts: () => request('/borrower/alerts'),
  getNotifications: () => request('/borrower/notifications')
};

// Hosted Checkout Endpoints (Public Sandbox Gateway)
export const checkoutApi = {
  getSession: (sessionId) => request(`/public/checkout/${encodeURIComponent(sessionId)}`),
  completeSandbox: (sessionId, paymentMethod) => request(`/public/checkout/${encodeURIComponent(sessionId)}/complete`, {
    method: 'POST',
    body: JSON.stringify({ paymentMethod })
  }),
  // Asks the gateway whether open checkouts were paid, in case its webhook could not reach us.
  sync: () => request('/public/checkout/sync', { method: 'POST' })
};

// Underwriter Endpoints
export const underwriterApi = {
  getQueue: () => request('/underwriter/queue?size=100'),
  reviewApplicant: (userId, reviewData) => request(`/underwriter/review/${userId}`, {
    method: 'POST',
    body: JSON.stringify(reviewData)
  }),
  getVerifiedBorrowers: () => request('/underwriter/borrowers?size=100'),
  overrideCreditLimit: (userId, data) => request(`/underwriter/credit-limit/${userId}`, {
    method: 'POST',
    body: JSON.stringify(data)
  }),
  getDelinquencies: () => request('/underwriter/delinquencies?size=100'),
  getPenaltyLogs: () => request('/underwriter/penalty-logs?size=100'),
  runDelinquencyCheck: () => request('/underwriter/delinquencies/run-check', {
    method: 'POST'
  }),
  dispatchReminders: () => request('/underwriter/reminders/dispatch', {
    method: 'POST'
  })
};

// Admin Endpoints
export const adminApi = {
  getMetrics: () => request('/admin/metrics'),
  getUsers: (page = 0, size = 50) => request(`/admin/users?page=${page}&size=${size}`, { withPage: true }),
  updateUserRoles: (userId, roles) => request(`/admin/users/${userId}/roles`, {
    method: 'PUT',
    body: JSON.stringify({ roles })
  }),
  toggleUserStatus: (userId) => request(`/admin/users/${userId}/toggle-status`, {
    method: 'PATCH'
  }),
  getParameters: () => request('/admin/parameters'),
  updateParameter: (key, paramValue) => request(`/admin/parameters/${encodeURIComponent(key)}`, {
    method: 'PUT',
    body: JSON.stringify({ paramValue })
  }),
  getAuditLogs: (page = 0, size = 50) => request(`/admin/audit-logs?page=${page}&size=${size}`, { withPage: true })
};
