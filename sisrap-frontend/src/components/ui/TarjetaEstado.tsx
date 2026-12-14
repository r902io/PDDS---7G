import type { ReactNode } from 'react';
import type { NombreForma } from '../iconos/formas';
import { IconoMapaSvg } from '../iconos';

/** La taza y la llave llenan menos su cuadro que el triángulo de avería: se acercan para igualarlos. */
const RADIO: Partial<Record<NombreForma, number>> = { refrigerio: 7.6, mantenimiento: 7.6 };

/**
 * Lo que tiene detenida a una unidad: avería, refrigerio o mantenimiento. Lleva en grande
 * el mismo icono del mapa, donde es demasiado pequeño para reconocerlo a la primera.
 */
export function TarjetaEstado({ forma, color, titulo, situacion, explicacion, children }: {
  forma: NombreForma;
  color: string;
  titulo: string;
  situacion: string;
  explicacion: string;
  children?: ReactNode;
}) {
  return (
    <section className="mb-3 rounded-lg border bg-bg p-3" style={{ borderColor: color }} aria-label={titulo}>
      <div className="mb-2 flex items-center gap-3">
        <IconoMapaSvg forma={forma} tamano={60} radio={RADIO[forma]} />
        <div className="min-w-0">
          <h3 className="text-base font-semibold text-texto">{titulo}</h3>
          <p className="text-xs text-texto first-letter:uppercase">{situacion}</p>
        </div>
      </div>
      <p className="mb-1.5 text-xs leading-snug text-texto2">{explicacion}</p>
      {children}
    </section>
  );
}

export function FilaEstado({ k, v }: { k: string; v: ReactNode }) {
  return (
    <p className="flex gap-2 py-0.5 text-xs">
      <span className="w-32 shrink-0 text-texto2">{k}</span>
      <span className="min-w-0 font-mono text-texto">{v}</span>
    </p>
  );
}
