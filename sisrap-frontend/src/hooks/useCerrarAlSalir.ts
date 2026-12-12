import { useEffect, useRef, type RefObject } from 'react';

/**
 * Cierra una ventana emergente con Esc y, si se pide, al pulsar fuera de ella.
 * Esc se queda aquí: no cancela además la selección del mapa.
 */
export function useCerrarAlSalir(
  ref: RefObject<HTMLElement | null>,
  abierta: boolean,
  cerrar: () => void,
  alPulsarFuera = true
): void {
  const accion = useRef(cerrar);
  accion.current = cerrar;

  useEffect(() => {
    if (!abierta) return;
    const alTeclear = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return;
      e.stopPropagation();
      accion.current();
    };
    const alPulsar = (e: PointerEvent) => {
      if (!ref.current?.contains(e.target as Node)) accion.current();
    };
    window.addEventListener('keydown', alTeclear, true);
    if (alPulsarFuera) window.addEventListener('pointerdown', alPulsar, true);
    return () => {
      window.removeEventListener('keydown', alTeclear, true);
      window.removeEventListener('pointerdown', alPulsar, true);
    };
  }, [abierta, alPulsarFuera, ref]);
}
