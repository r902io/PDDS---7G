import type { UsoTipo } from '../../types/api';
import { formatoEntero, formatoPorcentaje, formatoSoles } from '../../utilitarios/formato';
import { COLOR_TIPO, ETIQUETA_TIPO_PLURAL, ORDEN_TIPOS } from '../../utilitarios/vehiculos';
import { IconoMapaSvg } from '../iconos';

/** Cuánto trabajó cada tipo de unidad en la corrida: salidas, recorrido y costo. */
export function RepartoPorTipo({ uso }: { uso: UsoTipo[] }) {
  const costoTotal = uso.reduce((s, u) => s + u.costoSoles, 0);
  const filas = ORDEN_TIPOS.flatMap((tipo) => uso.find((u) => u.tipo === tipo) ?? []);
  return (
    <table className="w-full">
      <thead>
        <tr className="text-right text-texto2">
          <th className="pb-1 text-left font-semibold">Tipo</th>
          <th className="pb-1 font-semibold" title="Unidades que salieron al menos una vez, sobre el total del tipo">Usadas</th>
          <th className="pb-1 font-semibold">Km</th>
          <th className="pb-1 font-semibold">Costo</th>
        </tr>
      </thead>
      <tbody>
        {filas.map((u) => (
          <tr key={u.tipo} className="text-right font-mono text-texto">
            <td className="py-0.5 text-left font-sans">
              <span className="inline-flex items-center gap-1">
                <IconoMapaSvg forma={FORMA[u.tipo]} color={COLOR_TIPO[u.tipo]} tamano={18} />
                {ETIQUETA_TIPO_PLURAL[u.tipo]}
              </span>
            </td>
            <td>{formatoEntero(u.unidadesUsadas)} / {formatoEntero(u.cantidadTotal)}</td>
            <td>{formatoEntero(u.distanciaKm)}</td>
            <td title={costoTotal > 0 ? `${formatoPorcentaje((100 * u.costoSoles) / costoTotal)} del costo` : undefined}>{formatoSoles(u.costoSoles)}</td>
          </tr>
        ))}
        <tr className="border-t border-borde text-right font-mono font-semibold text-texto">
          <td className="pt-1 text-left font-sans">Total</td>
          <td className="pt-1">{formatoEntero(filas.reduce((s, u) => s + u.unidadesUsadas, 0))} / {formatoEntero(filas.reduce((s, u) => s + u.cantidadTotal, 0))}</td>
          <td className="pt-1">{formatoEntero(filas.reduce((s, u) => s + u.distanciaKm, 0))}</td>
          <td className="pt-1">{formatoSoles(costoTotal)}</td>
        </tr>
      </tbody>
    </table>
  );
}

const FORMA = { AUTO: 'auto', MOTO: 'moto', BICICLETA: 'bicicleta' } as const;
