import { useState, type ReactNode } from 'react';
import { useSimulacion } from '../estado/SimulacionContext';
import { navegar, type Vista } from '../estado/NavegacionApp';
import { ESCENARIOS, hayCorrida } from '../utilitarios/escenarios';
import { diaSimulado, ETIQUETA_TURNO, formatoFecha, formatoHora, horasEntre, turnoDe } from '../utilitarios/formato';
import { TiemposOperacion } from './TiemposOperacion';

export function Cabecera({ vista }: { vista: Vista }) {
  const { snapshot } = useSimulacion();
  const mostrarOperacion = vista.nombre === 'operacion' && hayCorrida(snapshot) && snapshot != null;
  const esOperacionDiaria = snapshot?.escenario === 'OPERACION_DIARIA';
  const [datosOperacionAbiertos, setDatosOperacionAbiertos] = useState(false);
  const escenario = snapshot?.escenario ? ESCENARIOS[snapshot.escenario] : null;
  const reloj = snapshot?.relojSimulado ?? null;
  const dia = diaSimulado(snapshot?.fechaHoraInicio, reloj);
  const turno = turnoDe(reloj);

  return (
    <header className="shrink-0 bg-panel border-b border-borde text-texto">
      <div className="flex min-h-10 flex-wrap items-center gap-x-5 gap-y-1 px-3 sm:px-5 py-0.5">
        <button
          onClick={() => navegar({ nombre: 'selector' })}
          className="min-h-9 text-lg font-bold tracking-wide focus-visible:outline-2 focus-visible:outline-mint"
          aria-label="SisRap · Inicio"
        >
          Sis<span className="text-mint">Rap</span>
        </button>

        <nav className="flex min-w-0 flex-1 flex-wrap items-center gap-0.5" aria-label="Secciones">
          <BotonNav activo={vista.nombre === 'selector'} onClick={() => navegar({ nombre: 'selector' })}>Escenarios</BotonNav>
          <BotonNav activo={vista.nombre === 'datos'} onClick={() => navegar({ nombre: 'datos' })}>Parámetros del escenario</BotonNav>
          <BotonNav activo={vista.nombre === 'operacion'} onClick={() => navegar({ nombre: 'operacion' })}>Operación</BotonNav>
          <BotonNav activo={vista.nombre === 'resultado'} onClick={() => navegar({ nombre: 'resultado' })}>Resultados</BotonNav>
        </nav>

        {mostrarOperacion && !esOperacionDiaria && (
          <button
            type="button"
            onClick={() => setDatosOperacionAbiertos((abiertos) => !abiertos)}
            className="inline-flex min-h-8 shrink-0 items-center gap-2 rounded-md border border-borde px-2.5 text-[11px] font-medium text-texto2 transition-colors hover:border-mint/60 hover:text-texto focus-visible:outline-2 focus-visible:outline-mint"
            aria-expanded={datosOperacionAbiertos}
            aria-controls="datos-cabecera-operacion"
            title={datosOperacionAbiertos ? 'Contraer cabecera de operación' : 'Desplegar cabecera de operación'}
          >
            <span>{datosOperacionAbiertos ? 'Ocultar tiempos' : 'Mostrar tiempos'}</span>
            <span aria-hidden="true" className="text-sm leading-none">{datosOperacionAbiertos ? '⌃' : '⌄'}</span>
          </button>
        )}
      </div>

      {mostrarOperacion && (esOperacionDiaria || datosOperacionAbiertos) && (
        esOperacionDiaria ? (
          <div id="datos-cabecera-operacion" className="border-t border-borde px-3 sm:px-5 py-2">
            <div className="flex items-center justify-center">
              <TiemposOperacion snapshot={snapshot} />
            </div>
          </div>
        ) : (
        <div
          id="datos-cabecera-operacion"
          className="border-t border-borde px-3 sm:px-5 py-1.5"
        >
          <div className="grid grid-cols-1 items-center gap-x-4 gap-y-2 lg:grid-cols-[minmax(190px,1fr)_minmax(560px,3fr)_minmax(190px,1fr)]">
            <div className="hidden lg:block" aria-hidden="true" />

            <div className="flex min-w-0 flex-wrap items-center justify-center gap-x-5 gap-y-1 text-center">
              <section className="min-w-[150px]">
                <p className="text-[10px] font-semibold uppercase tracking-wide text-texto2">Tiempo transcurrido simulado</p>
                <p className="mt-0.5 text-lg sm:text-xl font-semibold tabular-nums tracking-tight leading-tight text-texto">
                  {formatoDuracionSimulada(snapshot?.fechaHoraInicio, reloj)}
                </p>
              </section>

              <section className="min-w-[112px] border-l border-borde pl-4">
                <p className="text-[10px] font-semibold uppercase tracking-wide text-texto2">Hora simulada</p>
                <p className="text-xl sm:text-2xl font-bold tabular-nums tracking-tight leading-tight text-mint" aria-label="Hora simulada">
                  {formatoHora(reloj)}
                </p>
                <p className="text-[10px] text-texto2 tabular-nums">
                  {formatoFecha(reloj)}{dia != null && <> · Día {escenario?.diasTotales ? Math.min(dia, escenario.diasTotales) : dia}</>}
                </p>
              </section>

              <TiemposOperacion snapshot={snapshot} />
            </div>

            <section className="min-w-0 text-center lg:text-right">
              <p className="text-[10px] font-semibold uppercase tracking-wide text-texto2">Turno de trabajo</p>
              <p className="text-xs sm:text-sm font-semibold tabular-nums text-texto mt-0.5">
                {turno ? ETIQUETA_TURNO[turno] : '—'}
              </p>
            </section>
          </div>
        </div>
        )
      )}
    </header>
  );
}

function formatoDuracionSimulada(inicio: string | null | undefined, reloj: string | null | undefined): string {
  const horas = horasEntre(inicio, reloj);
  if (horas == null || !Number.isFinite(horas)) return '—';
  const segundos = Math.max(0, Math.floor(horas * 3600));
  const partes = [Math.floor(segundos / 3600), Math.floor(segundos / 60) % 60, segundos % 60];
  return partes.map(n => String(n).padStart(2, '0')).join(':');
}

function BotonNav({ activo, onClick, children }: { activo: boolean; onClick: () => void; children: ReactNode }) {
  return (
    <button
      onClick={onClick}
      aria-current={activo ? 'page' : undefined}
      className={`min-h-8 rounded-md px-2.5 py-1.5 text-xs sm:text-[13px] font-medium transition-colors focus-visible:outline-2 focus-visible:outline-mint ${activo ? 'bg-mint/10 text-mint' : 'text-texto2 hover:bg-panel2 hover:text-texto'}`}
    >
      {children}
    </button>
  );
}
