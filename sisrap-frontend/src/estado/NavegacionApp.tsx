import { useEffect, useState } from 'react';
import { flushSync } from 'react-dom';
import { leerVista, navegar as navegarOriginal, type Vista as VistaOriginal } from './navegacion';

export type Vista = VistaOriginal | { nombre: 'datos' };
export function navegar(vista: Vista) {
  if (vista.nombre === 'datos') window.location.hash = '#/datos';
  else navegarOriginal(vista);
}

const leer = (): Vista => /^#\/datos\/?$/.test(window.location.hash)
  ? { nombre: 'datos' } : leerVista(window.location.hash);

export function useVista(): Vista {
  const [vista, setVista] = useState<Vista>(leer);
  useEffect(() => {
    let enOperacion = leer().nombre === 'operacion';
    // La dirección se lee al aplicar el cambio: mientras se prepara la animación pudo llegar otro.
    const aplicar = () => setVista(leer());
    const actualizar = () => {
      const antes = enOperacion;
      enOperacion = leer().nombre === 'operacion';
      if (antes !== enOperacion) conTransicion(aplicar);
      else aplicar();
    };
    window.addEventListener('hashchange', actualizar);
    return () => window.removeEventListener('hashchange', actualizar);
  }, []);
  return vista;
}

const ESPERA_MAXIMA_MS = 300;

/**
 * Cambia de vista animando el paso entre la cabecera y el botón "Menú" de Operación; los
 * estilos están en index.css. Si el navegador no lo admite o el equipo pide menos
 * movimiento, el cambio es inmediato.
 */
function conTransicion(aplicar: () => void) {
  if (!('startViewTransition' in document) || window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
    aplicar();
    return;
  }
  let espera = 0;
  const transicion = document.startViewTransition(() => {
    window.clearTimeout(espera);
    flushSync(aplicar);
  });
  // Se rechaza cuando el navegador omite la animación, por ejemplo en una pestaña oculta. La vista cambia igual.
  transicion.ready.catch(() => {});
  // La vista cambia en el siguiente cuadro. Si el navegador no está dibujando, omitir la animación la destraba.
  espera = window.setTimeout(() => transicion.skipTransition(), ESPERA_MAXIMA_MS);
}
