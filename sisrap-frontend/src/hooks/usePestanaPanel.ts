import { useCallback, useRef, useState } from 'react';
import { conTransicion } from '../utilitarios/transicion';

/** Secciones del panel derecho, en el orden de sus iconos. */
export const SECCIONES = ['unidades', 'almacenes', 'envios', 'indicadores'] as const;
export type PestanaPanel = (typeof SECCIONES)[number];

/** Sección abierta del panel de Operación; null si está cerrado, que es como empieza cada vez. */
export function usePestanaPanel() {
  const [pestana, setPestana] = useState<PestanaPanel | null>(null);
  const actual = useRef(pestana);
  actual.current = pestana;

  /** De una sección a otra se funde el contenido. Abrir y cerrar lo anima el propio panel. */
  const cambiar = useCallback((siguiente: PestanaPanel | null) => {
    const desde = actual.current;
    if (!desde || !siguiente || desde === siguiente) {
      setPestana(siguiente);
      return;
    }
    const baja = SECCIONES.indexOf(siguiente) > SECCIONES.indexOf(desde);
    conTransicion(baja ? 'seccion-baja' : 'seccion-sube', () => setPestana(siguiente));
  }, []);

  /** Pasa a esa sección solo si el panel ya está abierto. */
  const mostrarSiAbierto = useCallback((seccion: PestanaPanel) => {
    if (actual.current) cambiar(seccion);
  }, [cambiar]);

  return { pestana, cambiar, mostrarSiAbierto };
}
