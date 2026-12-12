import type { Ocupacion } from '../../utilitarios/ocupacion';
import { COLOR_SEMAFORO, NOMBRE_NIVEL, type Medida } from '../../utilitarios/semaforo';

/** "37 % · Media", en el color de su nivel. */
export function ValorOcupacion({ ocupacion, medida }: { ocupacion: Ocupacion; medida: Medida }) {
  if (ocupacion.porcentaje == null || ocupacion.nivel == null) return <span className="text-texto2">Sin datos</span>;
  return (
    <span className="whitespace-nowrap font-semibold tabular-nums" style={{ color: COLOR_SEMAFORO[ocupacion.nivel] }}>
      {Math.round(ocupacion.porcentaje)} % · {NOMBRE_NIVEL[medida][ocupacion.nivel]}
    </span>
  );
}

/** Resumen de ocupación al inicio de cada lista, con el mismo cálculo que el indicador del mapa. */
export function IndicadorSemaforoGlobal({ titulo, ocupacion, medida, detalle }: {
  titulo: string;
  ocupacion: Ocupacion;
  medida: Medida;
  detalle: string;
}) {
  return (
    <section className="shrink-0 space-y-0.5 rounded-md border border-borde bg-panel2/70 px-2.5 py-1.5" aria-label={titulo}>
      <p className="flex items-center justify-between gap-2">
        <span className="text-xs font-semibold text-texto">{titulo}</span>
        <span className="text-sm"><ValorOcupacion ocupacion={ocupacion} medida={medida} /></span>
      </p>
      <p className="text-[11px] leading-snug text-texto2">{detalle}</p>
    </section>
  );
}
