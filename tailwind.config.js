/** @type {import('tailwindcss').Config} */
module.exports = {
  darkMode: 'class',
  content: ['./index.html'],
  theme: {
    extend: {
      fontFamily: {
        sans: ['system-ui', '-apple-system', 'BlinkMacSystemFont', '"Segoe UI"', 'Roboto', 'sans-serif'],
      },
      colors: {
        gworld: {
          bg: '#f7f5fb',
          card: '#ffffff',
          pastelLavender: '#ede9fe',
          pastelMint: '#d1fae5',
          pastelPeach: '#ffedd5',
          pastelSky: '#e0f2fe',
          pastelRose: '#ffe4e6',
          pastelAmber: '#fef3c7',
          darkBg: '#0e0d12',
          darkCard: '#181621',
          darkElevated: '#221f2e',
          darkBorder: '#2c283b'
        }
      },
      borderRadius: {
        squircle: '26px',
        pill: '9999px'
      }
    }
  },
  plugins: []
};
