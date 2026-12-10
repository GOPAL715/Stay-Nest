/// <reference types="vite/client" />

interface ImportMetaEnv {
  readonly VITE_API_BASE_URL: string;
  readonly VITE_ADMIN_PORTAL_URL?: string;
  readonly VITE_EMAIL_VERIFICATION_REQUIRED?: string;
  /** '__Host-XSRF-TOKEN' for same-site hardened deployments; unset = 'XSRF-TOKEN'. */
  readonly VITE_CSRF_COOKIE_NAME?: string;
}

interface ImportMeta {
  readonly env: ImportMetaEnv;
}
