import type { SnapshotSimulacion } from '../../types/api';
import { useSimulacion } from '../../estado/SimulacionContext';
import { ESCENARIOS } from '../../utilitarios/escenarios';
import { diaSimulado, formatoFechaHora } from '../../utilitarios/formato';
import { IconoDetener } from '../iconos';

const ESTADO: Record<string, { texto: string; clase: string }> = {
  EJECUTANDO: { texto: 'En ejecución', clase: 'text-mint' },
  PAUSADA: { texto: 'Pausada', clase: 'text-ambar' },
  FINALIZADA: { texto: 'Finalizada', clase: 'text-texto2' },
  DETENIDA: { texto: 'Detenida', clase: 'text-texto2' },
  ERROR: { texto: 'Con error', clase: 'text-rojo' },
};

/** Reloj de la corrida y su control, flotando sobre el mapa. */
export function RelojesOperacion({ snapshot, pedirDetener }: { snapshot: SnapshotSimulacion; pedirDetener: () => void }) {
  const { rol, accionEnCurso } = useSimulacion();
  const escenario = snapshot.escenario ? ESCENARIOS[snapshot.escenario] : null;
  if (!escenario) return null;
  const dia = diaSimulado(snapshot.fechaHoraInicio, snapshot.relojSimulado);
  const estado = ESTADO[snapshot.estado];

  return (
    <section aria-label="Corrida" className="w-72 rounded-lg border border-borde bg-panel/90 p-3 text-xs shadow-lg">
      <div className="flex items-start justify-between gap-2">
        <div className="min-w-0">
          <h2 className="truncate text-sm font-semibold text-texto">{escenario.tituloCorto}</h2>
          <p className="text-texto2">
            {dia != null && <>Día {dia}{escenario.diasTotales ? ` de ${escenario.diasTotales}` : ''} · </>}
            <span className={estado.clase}>{estado.texto}</span>
          </p>
        </div>
        {rol === 'CONTROLADOR' ? (
          <button
            type="button"
            onClick={pedirDetener}
            disabled={accionEnCurso === 'DETENER'}
            className="inline-flex shrink-0 items-center gap-1.5 rounded-md border border-rojo bg-rojo/15 px-2 py-1 font-medium text-rojo hover:bg-rojo/25"
          >
            <IconoDetener tamano={12} /> Detener
          </button>
        ) : rol === 'OBSERVADOR' ? (
          <span className="shrink-0 rounded-md border border-borde px-2 py-1 text-texto2" title="Otra sesión controla esta corrida. Aquí se ve el mismo estado, sin controles.">
            Observador
          </span>
        ) : null}
      </div>
      <p className="mt-2 text-lg font-semibold tabular-nums text-texto">{formatoFechaHora(snapshot.relojSimulado)}</p>
    </section>
  );
}
