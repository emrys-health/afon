import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { App } from './App';
// the typeface of the Afon wordmark, bundled so that it needs no network
import '@fontsource/ibm-plex-sans/latin-400.css';
import '@fontsource/ibm-plex-sans/latin-500.css';
import '@fontsource/ibm-plex-sans/latin-700.css';
import './styles.css';

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <App />
  </StrictMode>,
);
