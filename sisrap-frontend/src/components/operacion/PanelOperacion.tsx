import { useRef, type ComponentType, type PointerEvent, type ReactNode } from 'react';
import { usePreferencia } from '../../hooks/usePreferencia';
import { IconoAlmacen, IconoCerrar, IconoIndicadores, IconoPaquete, IconoVolante } from '../iconos';

export type PestanaPanel = 'unidades' | 'almacenes' | 'envios' | 'indicadores';

const PESTANAS: Array<{ id: PestanaPanel; titulo: string; Icono: ComponentType<{ tamano?: number }> }> = [
  { id: 'unidades', titulo: 'Unidades', Icono: IconoVolante },
  { id: 'almacenes', titulo: 'Almacenes', Icono: IconoAlmacen },
  { id: 'envios', titulo: 'Envíos', Icono: IconoPaquete },
  { id: 'indicadores', titulo: 'Indicadores', Icono: IconoIndicadores },
];

const ANCHO_INICIAL = 440;
const ANCHO_MINIMO = 360;
const ANCHO_MAXIMO_VW = 45;

const anchoValido = (valor: unknown) => typeof valor === 'number' && valor >= ANCHO_MINIMO;

/**
 * Único panel lateral de Operación. Cerrado es una franja con un icono por
 * pestaña; abierto resta ancho al mapa en pantallas grandes y se superpone
 * en las angostas.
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
  const abierta = PESTANAS.find((p) => p.id === pestana);

  return (
    <aside className="relative z-30 flex min-h-0 shrink-0 border-l border-borde bg-panel" aria-label="Panel de la operación">
      {abierta && (
        <section
          id="contenido-panel-operacion"
          role="tabpanel"
          aria-label={abierta.titulo}
          className="absolute inset-y-0 right-12 flex min-h-0 flex-col border-l border-borde bg-panel shadow-2xl lg:relative lg:right-auto lg:border-l-0 lg:shadow-none"
          style={{ width: ancho, maxWidth: `min(calc(100vw - 48px), max(${ANCHO_MINIMO}px, ${ANCHO_MAXIMO_VW}vw))` }}
        >
          <BordeRedimensionable ancho={ancho} alCambiar={setAncho} />
          <header className="flex shrink-0 items-center justify-between border-b border-borde py-1.5 pl-3 pr-2">
            <h2 className="text-sm font-semibold text-texto">{abierta.titulo}</h2>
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
          <div data-desplazable className="relative min-h-0 flex-1 overflow-y-auto overscroll-contain p-3 text-xs">{children}</div>
        </section>
      )}

      <div role="tablist" aria-orientation="vertical" aria-label="Secciones del panel" className="flex w-12 shrink-0 flex-col items-center gap-1 border-l border-borde py-2">
        {PESTANAS.map(({ id, titulo, Icono }) => {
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

/** Borde izquierdo del panel: arrastrarlo cambia su ancho y el mapa ocupa lo que queda. */
function BordeRedimensionable({ ancho, alCambiar }: { ancho: number; alCambiar: (ancho: number) => void }) {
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
      }}
      onPointerMove={alMover}
      onLostPointerCapture={() => { arrastre.current = null; }}
      className="absolute inset-y-0 -left-1 z-10 w-2 cursor-col-resize touch-none hover:bg-mint/40 active:bg-mint/60"
    />
  );
}
