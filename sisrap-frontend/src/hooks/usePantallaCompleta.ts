import { useCallback, useEffect, useMemo, useState, type RefObject } from 'react';

export interface PantallaCompleta {
  disponible: boolean;
  activa: boolean;
  alternar: () => void;
}

/** Fullscreen API sobre un contenedor. El navegador sale solo con Esc. */
export function usePantallaCompleta(ref: RefObject<HTMLElement | null>): PantallaCompleta {
  const [activa, setActiva] = useState(false);
  const disponible = typeof document !== 'undefined' && document.fullscreenEnabled === true;

  useEffect(() => {
    const actualizar = () => setActiva(document.fullscreenElement != null && document.fullscreenElement === ref.current);
    document.addEventListener('fullscreenchange', actualizar);
    return () => document.removeEventListener('fullscreenchange', actualizar);
  }, [ref]);

  const alternar = useCallback(() => {
    // El navegador puede negarse (por ejemplo, dentro de un iframe): la vista sigue igual.
    const cambio = document.fullscreenElement ? document.exitFullscreen() : ref.current?.requestFullscreen();
    cambio?.catch(() => undefined);
  }, [ref]);

  return useMemo(() => ({ disponible, activa, alternar }), [disponible, activa, alternar]);
}
