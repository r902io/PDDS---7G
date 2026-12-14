import { flushSync } from 'react-dom';

/** Qué se anima. Los estilos de cada una están al final de index.css. */
export type Transicion = 'navegacion' | 'ventana' | 'ventana-cambia' | 'seccion-baja' | 'seccion-sube';

const ESPERA_MAXIMA_MS = 300;

let enCurso: ViewTransition | null = null;

/**
 * Aplica un cambio de la pantalla animando solo las piezas (`data-pieza`) de esa
 * transición; el resto de la página sigue viva y responde a los clics. Si el navegador
 * no lo admite o el equipo pide menos movimiento, el cambio es inmediato.
 */
export function conTransicion(tipo: Transicion, aplicar: () => void): void {
  if (!('startViewTransition' in document) || window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
    aplicar();
    return;
  }
  const raiz = document.documentElement;
  raiz.dataset.transicion = tipo;

  let espera = 0;
  const transicion = document.startViewTransition(() => {
    window.clearTimeout(espera);
    flushSync(aplicar);
  });
  enCurso = transicion;

  // Se rechaza cuando el navegador omite la animación, por ejemplo en una pestaña oculta. El cambio se aplica igual.
  transicion.ready.catch(() => {});
  // El cambio se aplica en el siguiente cuadro. Si el navegador no está dibujando, omitir la animación lo destraba.
  espera = window.setTimeout(() => transicion.skipTransition(), ESPERA_MAXIMA_MS);

  // Si empezó otra antes de que esta terminara, la marca ya es de la nueva.
  const terminar = () => {
    if (enCurso !== transicion) return;
    enCurso = null;
    delete raiz.dataset.transicion;
  };
  transicion.finished.then(terminar, terminar);
}
