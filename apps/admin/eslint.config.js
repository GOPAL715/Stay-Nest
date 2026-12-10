import js from '@eslint/js';
import globals from 'globals';
import reactHooks from 'eslint-plugin-react-hooks';
import reactRefresh from 'eslint-plugin-react-refresh';
import tseslint from 'typescript-eslint';

/**
 * Flat ESLint config — StayNest admin/host portal (React 19 + TypeScript + Vite).
 *
 * Deliberately non type-aware (`tseslint.configs.recommended`): type-checked
 * linting is already enforced by `tsc -b` during `npm run build`, so running
 * the two together would only duplicate effort and slow CI down.
 */
export default tseslint.config(
  {
    ignores: ['dist', 'node_modules', 'coverage'],
  },
  {
    files: ['**/*.{ts,tsx}'],
    extends: [js.configs.recommended, ...tseslint.configs.recommended],
    languageOptions: {
      ecmaVersion: 2022,
      globals: globals.browser,
    },
    plugins: {
      'react-hooks': reactHooks,
      'react-refresh': reactRefresh,
    },
    rules: {
      ...reactHooks.configs.recommended.rules,
      // Classic rules only — the React-Compiler preset is intentionally not
      // enabled, it is not in use in this project and adds a lot of noise.
      'react-hooks/rules-of-hooks': 'error',
      'react-hooks/exhaustive-deps': 'warn',

      // Underscore-prefixed bindings are intentionally unused (e.g. omitting a
      // field from a payload via rest destructuring).
      '@typescript-eslint/no-unused-vars': [
        'error',
        {
          argsIgnorePattern: '^_',
          varsIgnorePattern: '^_',
          caughtErrorsIgnorePattern: '^_',
        },
      ],
    },
  },
  {
    // Component files may only export components; keeps HMR boundaries honest.
    files: ['src/components/**/*.{ts,tsx}'],
    rules: {
      'react-refresh/only-export-components': ['warn', { allowConstantExport: true }],
    },
  },
  {
    linterOptions: {
      // Fail if an `eslint-disable` comment no longer suppresses anything, so
      // stale directives do not silently linger.
      reportUnusedDisableDirectives: 'error',
    },
  },
);
