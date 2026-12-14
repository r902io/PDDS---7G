import { useLayoutEffect, useRef, useState, type ComponentType, type PointerEvent, type ReactNode } from 'react';
import { SECCIONES, type PestanaPanel } from '../../hooks/usePestanaPanel';
import { usePreferencia } from '../../hooks/usePreferencia';
import { IconoAlmacen, IconoCerrar, IconoIndicadores, IconoPaquete, IconoVolante } from '../iconos';

const PESTANAS: Record<PestanaPanel, { titulo: string; Icono: ComponentType<{ tamano?: number }> }> = {
  unidades: { titulo: 'Unidades', Icono: IconoVolante },
  almacenes: { titulo: 'Almacenes', Icono: IconoAlmacen },
  envios: { titulo: 'Envíos', Icono: IconoPaquete },
  indicadores: { titulo: 'Indicadores', Icono: IconoIndicadores },
};

const ANCHO_INICIAL = 440;
const ANCHO_MINIMO = 360;
const ANCHO_MAXIMO_VW = 45;
const LIMITE_ANCHO = `min(calc(100vw - 48px), max(${ANCHO_MINIMO}px, ${ANCHO_MAXIMO_VW}vw))`;

const anchoValido = (valor: unknown) => typeof valor === 'number' && valor >= ANCHO_MINIMO;

/**
 * Único panel lateral de Operación. Cerrado es una franja con un icono por
 * pestaña; abierto resta ancho al mapa en pantallas grandes y se superpone
 * en las angostas. Al abrirse y cerrarse se desliza, y el mapa se reacomoda a la par.
 */
export function PanelOperacion({
  pestana,
  alCambiar,
  children,
}: {
  /** Pestaña abierta; null si el panel está cerrado. */
  pestana: PestanaPanel | null;
  alCambiar: (pestana: PestanaPanel | null) => void;
  children: ReactNode;
}) {
  const [ancho, setAncho] = usePreferencia('sisrap.panel-operacion.ancho', ANCHO_INICIAL, anchoValido);
  const [arrastrando, setArrastrando] = useState(false);
  const abierto = pestana != null;
  const { caja, mostrada } = useUltimaSeccion(pestana, children);

  return (
    <aside className="relative z-30 flex min-h-0 shrink-0 border-l border-borde bg-panel" aria-label="Panel de la operación">
      {/* Se anima el ancho de la caja; el de la sección es fijo, así su texto no se reacomoda en el camino. */}
      <div
        ref={caja}
        style={{ width: abierto ? ancho : 0, maxWidth: LIMITE_ANCHO }}
        className={`absolute inset-y-0 right-12 shadow-2xl lg:relative lg:right-auto lg:shadow-none ${
          arrastrando ? '' : 'motion-safe:transition-[width] motion-safe:duration-[280ms] motion-safe:ease-in-out'
        }`}
      >
        {mostrada && (
          <>
            <div className="absolute inset-0 overflow-clip">
              <section
                id="contenido-panel-operacion"
                role="tabpanel"
                aria-label={PESTANAS[mostrada.pestana].titulo}
                inert={!abierto}
                className="absolute inset-y-0 left-0 flex min-h-0 flex-col border-l border-borde bg-panel lg:border-l-0"
                style={{ width: ancho, maxWidth: LIMITE_ANCHO }}
              >
                <header className="flex shrink-0 items-center justify-between border-b border-borde py-1.5 pl-3 pr-2">
                  <h2 className="text-sm font-semibold text-texto">{PESTANAS[mostrada.pestana].titulo}</h2>
                  <button
                    type="button"
                    onClick={() => alCambiar(null)}
                    aria-label="Cerrar el panel"
                    title="Cerrar el panel"
                    className="flex h-7 w-7 items-center justify-center rounded-md text-texto2 hover:bg-panel2 hover:text-texto"
                  >
                    <IconoCerrar tamano={19} />
                  </button>
                </header>
                {/* "relative": lo que se posiciona dentro se queda dentro y no agranda la página. */}
                <div
                  key={mostrada.pestana}
                  data-desplazable
                  data-pieza="seccion"
                  className="relative min-h-0 flex-1 overflow-y-auto overscroll-contain p-3 text-xs"
                >
                  {mostrada.contenido}
                </div>
              </section>
            </div>
            <BordeRedimensionable ancho={ancho} alCambiar={setAncho} alArrastrar={setArrastrando} />
          </>
        )}
      </div>

      <div role="tablist" aria-orientation="vertical" aria-label="Secciones del panel" className="flex w-12 shrink-0 flex-col items-center gap-1 border-l border-borde py-2">
        {SECCIONES.map((id) => {
          const { titulo, Icono } = PESTANAS[id];
          const activa = id === pestana;
          return (
            <button
              key={id}
              type="button"
              role="tab"
              aria-selected={activa}
              aria-controls={activa ? 'contenido-panel-operacion' : undefined}
              aria-label={titulo}
              title={activa ? `Cerrar ${titulo.toLowerCase()}` : titulo}
              onClick={() => alCambiar(activa ? null : id)}
              className={`flex h-10 w-10 items-center justify-center rounded-md border transition-colors ${
                activa ? 'border-mint bg-mint/10 text-mint' : 'border-transparent text-texto2 hover:bg-panel2 hover:text-texto'
              }`}
            >
              <Icono tamano={23} />
            </button>
          );
        })}
      </div>
    </aside>
  );
}

/** La sección abierta y, al cerrar el panel, la última: sigue a la vista hasta que la caja termina de deslizarse. */
function useUltimaSeccion(pestana: PestanaPanel | null, contenido: ReactNode) {
  const caja = useRef<HTMLDivElement | null>(null);
  const ultima = useRef<{ pestana: PestanaPanel; contenido: ReactNode } | null>(null);
  if (pestana) ultima.current = { pestana, contenido };

  const abierto = pestana != null;
  const [conservar, setConservar] = useState(abierto);
  useLayoutEffect(() => {
    if (abierto) {
      setConservar(true);
      return;
    }
    let vigente = true;
    const animaciones = caja.current?.getAnimations() ?? [];
    void Promise.allSettled(animaciones.map((a) => a.finished)).then(() => {
      if (vigente) setConservar(false);
    });
    return () => { vigente = false; };
  }, [abierto]);

  return { caja, mostrada: abierto || conservar ? ultima.current : null };
}

/** Borde izquierdo del panel: arrastrarlo cambia su ancho y el mapa ocupa lo que queda. */
function BordeRedimensionable({ ancho, alCambiar, alArrastrar }: {
  ancho: number;
  alCambiar: (ancho: number) => void;
  /** Mientras se arrastra, el ancho sigue al puntero sin animación. */
  alArrastrar: (arrastrando: boolean) => void;
}) {
  const arrastre = useRef<{ x: number; ancho: number } | null>(null);

  const limitar = (deseado: number) => {
    const maximo = Math.max(ANCHO_MINIMO, (window.innerWidth * ANCHO_MAXIMO_VW) / 100);
    return Math.round(Math.min(maximo, Math.max(ANCHO_MINIMO, deseado)));
  };
  const alMover = (e: PointerEvent<HTMLDivElement>) => {
    if (arrastre.current) alCambiar(limitar(arrastre.current.ancho - (e.clientX - arrastre.current.x)));
  };

  return (
    <div
      role="separator"
      aria-orientation="vertical"
      aria-label="Cambiar el ancho del panel"
      aria-valuenow={ancho}
      tabIndex={0}
      title="Arrastrar para cambiar el ancho"
      onKeyDown={(e) => {
        if (e.key === 'ArrowLeft') alCambiar(limitar(ancho + 20));
        if (e.key === 'ArrowRight') alCambiar(limitar(ancho - 20));
      }}
      onPointerDown={(e) => {
        e.preventDefault();
        e.currentTarget.setPointerCapture(e.pointerId);
        arrastre.current = { x: e.clientX, ancho };
        alArrastrar(true);
      }}
      onPointerMove={alMover}
      onLostPointerCapture={() => {
        arrastre.current = null;
        alArrastrar(false);
      }}
      className="absolute inset-y-0 -left-1 z-10 w-2 cursor-col-resize touch-none hover:bg-mint/40 active:bg-mint/60"
    />
  );
}
