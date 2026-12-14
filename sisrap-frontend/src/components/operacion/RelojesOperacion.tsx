import { useEffect, useLayoutEffect, useRef, type ReactNode, type Ref } from 'react';
import type { SnapshotSimulacion } from '../../types/api';
import { useFlujoVisual, useSimulacion } from '../../estado/SimulacionContext';
import { usePreferencia } from '../../hooks/usePreferencia';
import type { CanalReloj } from '../../utilitarios/canalReloj';
import { ESCENARIOS } from '../../utilitarios/escenarios';
import { diaSimulado, formatoFechaHora, formatoHora, horasEntre } from '../../utilitarios/formato';
import { leerRegistroReal } from '../../utilitarios/tiempoReal';
import { IconoChevronAbajo, IconoChevronArriba, IconoDetener } from '../iconos';

const ESTADO: Record<SnapshotSimulacion['estado'], { texto: string; clase: string }> = {
  EJECUTANDO: { texto: 'En ejecución', clase: 'text-mint' },
  PAUSADA: { texto: 'Pausada', clase: 'text-ambar' },
  FINALIZADA: { texto: 'Finalizada', clase: 'text-azul' },
  DETENIDA: { texto: 'Detenida', clase: 'text-texto2' },
  ERROR: { texto: 'Con error', clase: 'text-rojo' },
};

/** En pantallas angostas empieza contraída: solo el momento simulado. */
const contraidaInicial = () => typeof window !== 'undefined' && window.innerWidth < 1024;

const dos = (n: number) => String(n).padStart(2, '0');

/** "1 d 05 h 23 min" */
function duracionSimulada(inicio: string | null, momento: string | null): string {
  const horas = horasEntre(inicio, momento);
  if (horas == null) return '—';
  const minutos = Math.max(0, Math.floor(horas * 60 + 1e-6));
  return `${Math.floor(minutos / 1440)} d ${dos(Math.floor(minutos / 60) % 24)} h ${dos(minutos % 60)} min`;
}

/** "00 h 12 min" */
function duracionReal(ms: number | null): string {
  if (ms == null) return '—';
  const minutos = Math.max(0, Math.floor(ms / 60_000));
  return `${dos(Math.floor(minutos / 60))} h ${dos(minutos % 60)} min`;
}

function momentoActual(): string {
  const d = new Date();
  return `${dos(d.getDate())}/${dos(d.getMonth() + 1)}/${d.getFullYear()} ${dos(d.getHours())}:${dos(d.getMinutes())}`;
}

const escribir = (elemento: HTMLElement | null, texto: string) => {
  if (elemento && elemento.textContent !== texto) elemento.textContent = texto;
};

/**
 * Relojes y control de la corrida, flotando sobre el mapa.
 *
 * Los cuatro tiempos se escriben directo en la página: los simulados siguen el
 * instante que dibuja el mapa y los reales, el reloj de este equipo.
 */
export function RelojesOperacion({
  snapshot,
  canal,
  pedirDetener,
}: {
  snapshot: SnapshotSimulacion;
  canal: CanalReloj;
  pedirDetener: () => void;
}) {
  const { rol, accionEnCurso } = useSimulacion();
  const flujo = useFlujoVisual();
  const [contraida, setContraida] = usePreferencia('sisrap.relojes.contraida', contraidaInicial(), (v) => typeof v === 'boolean');

  const simulado = useRef<HTMLElement | null>(null);
  const simuladoTranscurrido = useRef<HTMLElement | null>(null);
  const dia = useRef<HTMLElement | null>(null);
  const actual = useRef<HTMLElement | null>(null);
  const realTranscurrido = useRef<HTMLElement | null>(null);

  const escenario = snapshot.escenario ? ESCENARIOS[snapshot.escenario] : null;
  const diasTotales = escenario?.diasTotales ?? null;
  const { estado, fechaHoraInicio, relojSimulado, idSimulacion, inicioReal, finReal } = snapshot;
  const animada = estado === 'EJECUTANDO';

  // Tiempos simulados. Con la corrida detenida manda el snapshot, no el último cuadro dibujado.
  useLayoutEffect(() => {
    const mostrar = (momento: string | null) => {
      escribir(simulado.current, formatoFechaHora(momento));
      escribir(simuladoTranscurrido.current, duracionSimulada(fechaHoraInicio, momento));
      const n = diaSimulado(fechaHoraInicio, momento);
      escribir(dia.current, n == null ? '' : diasTotales ? `Día ${Math.min(n, diasTotales)} de ${diasTotales}` : `Día ${n}`);
    };
    if (!animada) {
      mostrar(relojSimulado);
      return;
    }
    mostrar(canal.actual ?? relojSimulado);
    return canal.suscribir(mostrar);
  }, [canal, animada, animada ? null : relojSimulado, fechaHoraInicio, diasTotales, contraida]);

  // Tiempos reales, corregidos con la hora del servidor: el reloj de este equipo puede estar corrido.
  useEffect(() => {
    const respaldo = idSimulacion == null ? null : leerRegistroReal(idSimulacion);
    const inicio = inicioReal ? Date.parse(inicioReal) : respaldo?.inicio ?? null;
    const fin = finReal ? Date.parse(finReal) : inicioReal ? null : respaldo?.fin ?? null;
    const mostrar = () => {
      escribir(actual.current, momentoActual());
      const ahora = Date.now() - (inicioReal ? flujo?.desfaseServidorMs ?? 0 : 0);
      escribir(realTranscurrido.current, duracionReal(inicio == null ? null : (fin ?? ahora) - inicio));
    };
    mostrar();
    const id = setInterval(mostrar, 1_000);
    return () => clearInterval(id);
  }, [flujo, idSimulacion, inicioReal, finReal, contraida]);

  if (!escenario) return null;

  if (contraida) {
    return (
      <button
        type="button"
        onClick={() => setContraida(false)}
        aria-expanded={false}
        title="Mostrar los relojes y el control de la corrida"
        className="inline-flex min-h-9 items-center gap-2 rounded-full border border-borde bg-panel/90 px-3.5 text-sm font-semibold tabular-nums text-texto shadow-lg hover:border-texto2"
      >
        <span className="sr-only">Momento simulado</span>
        <span ref={simulado as Ref<HTMLSpanElement>} />
        <IconoChevronAbajo tamano={14} />
      </button>
    );
  }

  const { texto, clase } = ESTADO[estado];
  return (
    <section aria-label="Relojes y control de la corrida" className="relative w-[264px] rounded-lg border border-borde bg-panel/90 text-xs shadow-lg">
      <header className="flex items-center gap-2 px-3 pt-2.5">
        <h2 className="min-w-0 flex-1 truncate text-sm font-semibold text-texto" title={escenario.titulo}>{escenario.tituloCorto}</h2>
        {rol === 'CONTROLADOR' && (
          <button
            type="button"
            onClick={pedirDetener}
            disabled={accionEnCurso === 'DETENER'}
            className="inline-flex shrink-0 items-center gap-1.5 rounded-md border border-rojo bg-rojo/15 px-2 py-1 font-medium text-rojo enabled:hover:bg-rojo/25 disabled:opacity-60"
          >
            <IconoDetener tamano={12} /> Detener
          </button>
        )}
        <button
          type="button"
          onClick={() => setContraida(true)}
          aria-expanded
          aria-label="Contraer los relojes"
          title="Contraer: deja solo el momento simulado"
          className="-mr-1 flex h-[26px] w-6 shrink-0 items-center justify-center rounded-md text-texto2 hover:bg-panel2 hover:text-texto"
        >
          <IconoChevronArriba tamano={15} />
        </button>
      </header>
      <p className="px-3 pb-2 pt-0.5 text-texto2">
        <span ref={dia as Ref<HTMLSpanElement>} /> · <span className={`font-medium ${clase}`}>{texto}</span>
        {rol !== 'SIN_CORRIDA' && (
          <span
            title={rol === 'CONTROLADOR'
              ? 'Esta sesión inició la corrida y es la única que puede detenerla.'
              : 'Otra sesión controla esta corrida. Aquí se ve el mismo estado, sin controles.'}
          >
            {' · '}{rol === 'CONTROLADOR' ? 'Controlador' : 'Observador'}
          </span>
        )}
      </p>

      <dl className="grid grid-cols-2 gap-x-2 gap-y-2 border-t border-borde px-3 py-2">
        <Tiempo etiqueta="Momento simulado"><span ref={simulado as Ref<HTMLSpanElement>} /></Tiempo>
        <Tiempo etiqueta="Transcurrido simulado"><span ref={simuladoTranscurrido as Ref<HTMLSpanElement>} /></Tiempo>
        <Tiempo etiqueta="Momento actual"><span ref={actual as Ref<HTMLSpanElement>} /></Tiempo>
        <Tiempo etiqueta="Transcurrido real"><span ref={realTranscurrido as Ref<HTMLSpanElement>} /></Tiempo>
      </dl>

      <Jornada snapshot={snapshot} />
    </section>
  );
}

function Tiempo({ etiqueta, children }: { etiqueta: string; children: ReactNode }) {
  return (
    <div>
      <dt className="whitespace-nowrap text-[10.5px] text-texto2">{etiqueta}</dt>
      <dd className="whitespace-nowrap text-sm font-semibold tabular-nums text-texto">{children}</dd>
    </div>
  );
}

function Jornada({ snapshot }: { snapshot: SnapshotSimulacion }) {
  const { jornada } = snapshot;
  if (!jornada) return null;
  const descansando = snapshot.unidadesEnRefrigerio ?? 0;
  return (
    <footer className="border-t border-borde px-3 py-2 leading-relaxed text-texto2">
      <p>
        Turno {jornada.turno}:{' '}
        <span className="tabular-nums text-texto">{formatoHora(jornada.inicio)} a {formatoHora(jornada.fin)}</span>
      </p>
      <p title="Cada unidad descansa una hora dentro de esta ventana, en la franja que le toca: la flota nunca se detiene entera.">
        Refrigerio escalonado{' '}
        <span className="whitespace-nowrap tabular-nums text-texto">
          {formatoHora(jornada.refrigerioInicio)} a {formatoHora(jornada.refrigerioFin)}
        </span>{' · '}
        <span className={`whitespace-nowrap ${descansando > 0 ? 'text-texto' : ''}`}>{descansando} UT en refrigerio</span>
      </p>
    </footer>
  );
}
