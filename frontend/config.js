// Runtime configuration for Kanishk HRM Frontend.
// Safe public values ONLY (never put CLERK_SECRET_KEY or DB passwords in client code).
const __hrmSameOrigin = typeof window !== 'undefined' && (
    window.location.port === '8080' ||
    window.location.pathname === '/hrm' ||
    window.location.pathname.startsWith('/hrm/')
);

window.HRM_API_BASE = window.HRM_API_BASE || (
    __hrmSameOrigin
        ? '/api'
        : 'https://sppmbetepxgtyzdisgcq.supabase.co/functions/v1/api'
);

window.HRM_ANALYTICS_API_BASE = window.HRM_ANALYTICS_API_BASE || (
    __hrmSameOrigin
        ? '/api'
        : 'https://sppmbetepxgtyzdisgcq.supabase.co/functions/v1/analytics'
);

window.CLERK_PUBLISHABLE_KEY = window.CLERK_PUBLISHABLE_KEY || 'pk_test_cG9zaXRpdmUtY2FpbWFuLTcxOTAuY2xlcmsuYWNjb3VudHMuZGV2JA';
