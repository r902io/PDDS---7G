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
