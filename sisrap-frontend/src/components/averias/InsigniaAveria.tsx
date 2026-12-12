import type { AveriaUnidad } from '../../types/api';
import { AVERIAS } from '../../utilitarios/averias';

/** "Avería T2" con el color de su tipo, para listas y fichas. */
export function InsigniaAveria({ averia, titulo }: { averia: AveriaUnidad; titulo?: string }) {
  const { numero, color, colorNumero } = AVERIAS[averia.tipo];
  return (
    <span
      title={titulo}
      className="inline-block whitespace-nowrap rounded px-1 text-[10px] font-bold leading-4"
      style={{ backgroundColor: color, color: colorNumero }}
    >
      Avería T{numero}
    </span>
  );
}
