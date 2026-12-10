export default {
  plugins: {
    // Tailwind CSS v4: the PostCSS plugin is the integration point, and
    // vendor prefixing is handled internally (Lightning CSS), so there
    // is no separate autoprefixer step any more.
    '@tailwindcss/postcss': {},
  },
};
