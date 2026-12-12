import type { ReactNode } from 'react';
import type { AveriaUnidad } from '../../types/api';
import { useParametrosAverias } from '../../estado/SemaforoVehiculos';
import { AVERIAS, duracionEnHoras, reglaAveria, situacionAveria } from '../../utilitarios/averias';
import { formatoCoordenada, horaEnContexto, horasEntre } from '../../utilitarios/formato';
import { IconoMapaSvg } from '../iconos';

/** Estado de la avería de una unidad: qué tipo es, en qué etapa está y cuánto le falta. */
export function SeccionAveria({ averia, reloj }: { averia: AveriaUnidad; reloj: string | null }) {
  const parametros = useParametrosAverias();
  const aspecto = AVERIAS[averia.tipo];
  const hora = (iso: string) => horaEnContexto(iso, reloj?.slice(0, 10) ?? null);
  const conTaller = averia.tipo !== 'TIPO1_MENOR';
  const siguiente = averia.enTaller || !conTaller ? averia.horaRetornoEstimada : averia.finInmovilizacion;
  const restante = horasEntre(reloj, siguiente);

  return (
    <section className="mb-3 rounded-lg border bg-bg p-3" style={{ borderColor: aspecto.color }} aria-label="Avería">
      <div className="mb-1.5 flex items-center gap-2">
        <IconoMapaSvg forma={aspecto.forma} tamano={30} />
        <div className="min-w-0">
          <h3 className="text-sm font-semibold text-texto">{aspecto.nombre}, {aspecto.gravedad}</h3>
          <p className="text-xs text-texto first-letter:uppercase">{situacionAveria(averia, reloj)}</p>
        </div>
      </div>
      <p className="mb-1.5 text-xs leading-snug text-texto2">{reglaAveria(averia.tipo, parametros)}</p>
      <Fila k="Ocurrió" v={`${hora(averia.fechaOcurrencia)} en ${formatoCoordenada(averia.x, averia.y)}`} />
      <Fila k="Inmovilizada hasta" v={hora(averia.finInmovilizacion)} />
      {conTaller && <Fila k="En taller hasta" v={`${hora(averia.horaRetornoEstimada)}, almacén central`} />}
      <Fila
        k="Tiempo restante"
        v={restante == null ? 'Sin dato' : (
          <>
            {duracionEnHoras(Math.max(0, restante))}{' '}
            <span className="font-sans text-texto2">{averia.enTaller || !conTaller ? 'para volver a operar' : 'para pasar al taller'}</span>
          </>
        )}
      />
    </section>
  );
}

function Fila({ k, v }: { k: string; v: ReactNode }) {
  return (
    <p className="flex gap-3 py-0.5 text-[13px]">
      <span className="w-28 shrink-0 text-texto2">{k}</span>
      <span className="min-w-0 font-mono text-texto">{v}</span>
    </p>
  );
}
