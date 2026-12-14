import { useRef, useState, type ReactNode } from 'react';
import type { PantallaCompleta } from '../../hooks/usePantallaCompleta';
import { useCerrarAlSalir } from '../../hooks/useCerrarAlSalir';
import { ZOOM_MAXIMO } from '../../hooks/useMapaOperacion';
import { conTransicion } from '../../utilitarios/transicion';
import {
  IconoBloqueo,
  IconoCapas,
  IconoCerrar,
  IconoEncuadrar,
  IconoFiltro,
  IconoPantallaCompleta,
  IconoPaquete,
  IconoRegistrar,
  IconoSalirPantallaCompleta,
} from '../iconos';
import type { TipoRegistro } from './RegistrarEnMapaModal';

type Ventana = 'leyenda' | 'filtros' | 'registro';

const VENTANAS: Record<Ventana, { titulo: string; ancho: string }> = {
  leyenda: { titulo: 'Leyenda', ancho: 'w-[790px]' },
  filtros: { titulo: 'Filtros', ancho: 'w-[400px]' },
  registro: { titulo: 'Registrar en el mapa', ancho: 'w-[340px]' },
};

interface Props {
  zoom: number;
  /** La ciudad ya se ve completa y centrada. */
  encuadrado: boolean;
  encuadrar: () => void;
  acercar: () => void;
  alejar: () => void;
  pantalla: PantallaCompleta;
  leyenda: ReactNode;
  filtros: ReactNode;
  filtrosActivos: number;
  /** Abre el registro de un pedido o un bloqueo. */
  registrar: (tipo: TipoRegistro) => void;
  /** Por qué no se puede registrar ahora; null si se puede. */
  motivoSinRegistro: string | null;
}

/**
 * Controles del mapa, agrupados abajo a la izquierda. Sus ventanas se abren encima de
 * ellos. Si la pantalla es baja no caben debajo de la tarjeta de relojes y se abren a su
 * lado; en un mapa angosto, sobre la tarjeta.
 */
export function ControlesMapa({
  zoom,
  encuadrado,
  encuadrar,
  acercar,
  alejar,
  pantalla,
  leyenda,
  filtros,
  filtrosActivos,
  registrar,
  motivoSinRegistro,
}: Props) {
  const [ventana, setVentana] = useState<Ventana | null>(null);
  const contenedor = useRef<HTMLDivElement | null>(null);
  // Al pasar de una a otra es la misma ventana, que cambia de tamaño y de contenido.
  const cambiar = (siguiente: Ventana | null) =>
    conTransicion(ventana && siguiente ? 'ventana-cambia' : 'ventana', () => setVentana(siguiente));
  // Quedan abiertas mientras se usa el mapa: se cierran con Esc, su botón o la X.
  useCerrarAlSalir(contenedor, ventana != null, () => cambiar(null), false);
  const alternar = (v: Ventana) => cambiar(ventana === v ? null : v);
  const sinAcercar = zoom === 1;
  const abrirRegistro = (tipo: TipoRegistro) => {
    // Sin animación: el formulario que se abre la taparía.
    setVentana(null);
    registrar(tipo);
  };

  return (
    <div ref={contenedor} className={`absolute bottom-3 left-3 max-w-[calc(100%-24px)] ${ventana ? 'z-30 @min-[700px]:z-10' : 'z-10'}`}>
      {ventana && (
        <section
          id="ventana-mapa"
          data-pieza="ventana"
          aria-label={VENTANAS[ventana].titulo}
          className={`absolute bottom-full left-(--corrimiento) mb-2 flex max-h-[min(calc(100vh-120px),560px)] max-w-[max(300px,calc(100cqw-24px-var(--corrimiento)-var(--ancho-detalle)))] flex-col rounded-lg border border-borde bg-panel/95 shadow-2xl [--corrimiento:0px] @min-[700px]:pantalla-baja:[--corrimiento:308px] ${VENTANAS[ventana].ancho}`}
        >
          <header className="flex shrink-0 items-center justify-between border-b border-borde py-1.5 pl-3 pr-2">
            <h2 className="text-sm font-semibold text-texto">{VENTANAS[ventana].titulo}</h2>
            <button type="button" onClick={() => cambiar(null)} aria-label="Cerrar ventana" title="Cerrar" className="flex h-7 w-7 items-center justify-center rounded-md text-texto2 hover:bg-panel2 hover:text-texto">
              <IconoCerrar tamano={18} />
            </button>
          </header>
          <div className="@container relative min-h-0 overflow-y-auto p-3 text-xs">
            {ventana === 'leyenda' && leyenda}
            {ventana === 'filtros' && filtros}
            {ventana === 'registro' && (
              <div className="space-y-2">
                <Opcion icono={<IconoPaquete tamano={21} />} titulo="Pedido" detalle="Cliente, cantidad, plazo y ubicación" alPulsar={() => abrirRegistro('PEDIDO')} bloqueada={motivoSinRegistro != null} />
                <Opcion icono={<IconoBloqueo tamano={21} />} titulo="Bloqueo" detalle="Tramos de calle y horario" alPulsar={() => abrirRegistro('BLOQUEO')} bloqueada={motivoSinRegistro != null} />
                {motivoSinRegistro && <p className="text-texto2">{motivoSinRegistro}</p>}
              </div>
            )}
          </div>
        </section>
      )}

      <div className="flex flex-wrap gap-1.5">
        <Grupo>
          <Control etiqueta="Ciudad completa" titulo={encuadrado ? 'El mapa ya muestra la ciudad completa y centrada' : 'Centrar y mostrar la ciudad completa'} alPulsar={encuadrar} bloqueado={encuadrado}>
            <IconoEncuadrar tamano={19} />
          </Control>
          <Control etiqueta="Acercar" titulo={zoom >= ZOOM_MAXIMO ? 'El mapa ya está en el acercamiento máximo' : 'Acercar'} alPulsar={acercar} bloqueado={zoom >= ZOOM_MAXIMO}>
            <span aria-hidden="true" className="text-base font-bold leading-none">+</span>
          </Control>
          <Control etiqueta="Alejar" titulo={sinAcercar ? 'El mapa ya muestra la ciudad completa' : 'Alejar'} alPulsar={alejar} bloqueado={sinAcercar}>
            <span aria-hidden="true" className="text-base font-bold leading-none">−</span>
          </Control>
          {pantalla.disponible && (
            <Control
              etiqueta={pantalla.activa ? 'Salir de pantalla completa' : 'Pantalla completa'}
              titulo={pantalla.activa ? 'Salir de pantalla completa (Esc)' : 'Pantalla completa'}
              alPulsar={pantalla.alternar}
            >
              {pantalla.activa ? <IconoSalirPantallaCompleta tamano={19} /> : <IconoPantallaCompleta tamano={19} />}
            </Control>
          )}
        </Grupo>
        <Grupo>
          <Control etiqueta="Leyenda" alPulsar={() => alternar('leyenda')} abierto={ventana === 'leyenda'}>
            <IconoCapas tamano={19} /> <span>Leyenda</span>
          </Control>
          <Control
            etiqueta={filtrosActivos > 0 ? `Filtros, ${filtrosActivos} ${filtrosActivos === 1 ? 'activo' : 'activos'}` : 'Filtros'}
            alPulsar={() => alternar('filtros')}
            abierto={ventana === 'filtros'}
          >
            <IconoFiltro tamano={19} /> <span>Filtros</span>
            {filtrosActivos > 0 && (
              <span className="rounded-full bg-mint px-1.5 text-2xs font-bold leading-5 text-bg">{filtrosActivos}</span>
            )}
          </Control>
        </Grupo>
        <Grupo>
          <Control etiqueta="Registrar" titulo="Registrar un pedido o un bloqueo" alPulsar={() => alternar('registro')} abierto={ventana === 'registro'}>
            <IconoRegistrar tamano={19} /> <span>Registrar</span>
          </Control>
        </Grupo>
      </div>
    </div>
  );
}

function Opcion({ icono, titulo, detalle, alPulsar, bloqueada }: {
  icono: ReactNode;
  titulo: string;
  detalle: string;
  alPulsar: () => void;
  bloqueada: boolean;
}) {
  return (
    <button
      type="button"
      onClick={alPulsar}
      disabled={bloqueada}
      className="flex w-full items-center gap-2.5 rounded-md border border-borde bg-panel2 px-2.5 py-2 text-left text-texto enabled:hover:border-mint disabled:cursor-not-allowed disabled:text-texto2/60"
    >
      <span className="shrink-0">{icono}</span>
      <span>
        <span className="block text-xs font-semibold">{titulo}</span>
        <span className={bloqueada ? '' : 'text-texto2'}>{detalle}</span>
      </span>
    </button>
  );
}

function Grupo({ children }: { children: ReactNode }) {
  return <div className="flex divide-x divide-borde overflow-hidden rounded-lg border border-borde bg-panel/90 shadow-lg">{children}</div>;
}

function Control({
  etiqueta,
  titulo = etiqueta,
  alPulsar,
  bloqueado = false,
  abierto,
  children,
}: {
  etiqueta: string;
  titulo?: string;
  alPulsar: () => void;
  bloqueado?: boolean;
  /** Solo para los botones que abren una ventana. */
  abierto?: boolean;
  children: ReactNode;
}) {
  return (
    <button
      type="button"
      onClick={alPulsar}
      disabled={bloqueado}
      aria-label={etiqueta}
      title={titulo}
      aria-expanded={abierto}
      aria-controls={abierto ? 'ventana-mapa' : undefined}
      className={`inline-flex h-10 min-w-10 items-center justify-center gap-1.5 px-2.5 text-xs font-medium disabled:cursor-not-allowed disabled:text-texto2/60 ${
        abierto ? 'bg-mint/15 text-mint' : 'text-texto enabled:hover:bg-panel2'
      }`}
    >
      {children}
    </button>
  );
}
