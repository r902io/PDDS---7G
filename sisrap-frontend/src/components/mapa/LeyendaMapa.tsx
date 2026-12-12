import type { ReactNode } from 'react';
import { COLOR_TIPO } from '../../utilitarios/vehiculos';
import type { NombreForma } from '../iconos/formas';
import { IconoMapaSvg } from '../iconos';

/** Contenido de la leyenda: los mismos símbolos que se dibujan en el mapa. */
export function LeyendaMapa() {
  return (
    <div className="space-y-3">
      <Seccion titulo="Unidades y almacenes">
        <Simbolo forma="auto" color={COLOR_TIPO.AUTO} texto="Auto (TA)" />
        <Simbolo forma="almacenCentral" texto="Almacén central" />
        <Simbolo forma="moto" color={COLOR_TIPO.MOTO} texto="Moto (TM)" />
        <Simbolo forma="almacenIntermedio" texto="Almacén intermedio" />
        <Simbolo forma="bicicleta" color={COLOR_TIPO.BICICLETA} texto="Bicicleta (TB)" />
        <Elemento icono={<span className="flex h-[18px] w-[18px] items-center justify-center rounded-full border border-texto bg-panel2 font-mono text-[10px] text-texto">3</span>} texto="Varias unidades juntas" />
      </Seccion>
      <Seccion titulo="Incidencias">
        <Simbolo forma="averiaTipo1" texto="Avería tipo 1" />
        <Simbolo forma="averiaTipo2" texto="Avería tipo 2" />
        <Simbolo forma="averiaTipo3" texto="Avería tipo 3" />
        <Simbolo forma="mantenimiento" texto="En mantenimiento" />
        <Simbolo forma="bloqueo" texto="Tramo bloqueado" />
      </Seccion>
      <Seccion titulo="Pedidos y rutas">
        <Simbolo forma="destinoCliente" color={COLOR_TIPO.AUTO} texto="Destino de una ruta" />
        <Elemento icono={<Punto clase="bg-ambar" />} texto="Pedido pendiente" />
        <Elemento icono={<Linea />} texto="Ruta real del envío" />
        <Elemento icono={<Punto clase="bg-azul" />} texto="Pedido en ruta" />
        <Elemento icono={<Linea discontinua />} texto="Ruta estimada" />
        <Elemento icono={<Punto clase="bg-rojo" />} texto="Pedido fuera de plazo" />
      </Seccion>
      <p className="text-texto2">Punteado sobre un bloqueo: tramo previsto que todavía no es transitable.</p>
    </div>
  );
}

function Seccion({ titulo, children }: { titulo: string; children: ReactNode }) {
  return (
    <section>
      <h3 className="mb-1 font-semibold text-texto">{titulo}</h3>
      <div className="grid grid-cols-2 gap-x-3 gap-y-1">{children}</div>
    </section>
  );
}

function Elemento({ icono, texto }: { icono: ReactNode; texto: string }) {
  return (
    <div className="flex items-center gap-1.5 text-texto2">
      <span className="flex h-[22px] w-[22px] shrink-0 items-center justify-center">{icono}</span>
      {texto}
    </div>
  );
}

function Simbolo({ forma, color, texto }: { forma: NombreForma; color?: string; texto: string }) {
  return <Elemento icono={<IconoMapaSvg forma={forma} color={color} tamano={22} />} texto={texto} />;
}

const Punto = ({ clase }: { clase: string }) => <span className={`h-2.5 w-2.5 rounded-full ${clase}`} />;

const Linea = ({ discontinua = false }: { discontinua?: boolean }) => (
  <svg width={22} height={10} aria-hidden="true">
    <line x1={1} y1={5} x2={21} y2={5} stroke="currentColor" strokeWidth={2.4} strokeDasharray={discontinua ? '5 4' : undefined} />
  </svg>
);
