import type { ReactNode } from 'react';
import { useParametrosAverias, useRangosAlmacenes, useRangosSemaforo } from '../../estado/SemaforoVehiculos';
import { AVERIAS, ORDEN_AVERIAS, reglaCortaAveria } from '../../utilitarios/averias';
import { COLOR_TIPO } from '../../utilitarios/vehiculos';
import type { NombreForma } from '../iconos/formas';
import { IconoMapaSvg } from '../iconos';
import { NivelesSemaforo } from '../panel/BotonesSemaforo';

/** Contenido de la leyenda: los mismos símbolos y colores que se dibujan en el mapa. */
export function LeyendaMapa() {
  const rangosUnidades = useRangosSemaforo();
  const rangosAlmacenes = useRangosAlmacenes();
  const averias = useParametrosAverias();
  return (
    <div className="space-y-2">
      <Seccion titulo="Unidades y almacenes">
        <Simbolo forma="auto" texto="Auto (TA)" />
        <Simbolo forma="moto" texto="Moto (TM)" />
        <Simbolo forma="bicicleta" texto="Bicicleta (TB)" />
        <Simbolo forma="almacenCentral" texto="Almacén central" />
        <Simbolo forma="almacenIntermedio" texto="Almacén intermedio" />
        <Elemento icono={<span className="flex h-[18px] w-[18px] items-center justify-center rounded-full border border-texto bg-panel2 font-mono text-2xs text-texto">3</span>} texto="Varias unidades juntas" />
        <Simbolo forma="refrigerio" texto="Unidad en refrigerio" />
      </Seccion>
      <section>
        <h3 className="mb-1 font-semibold text-texto">Color según la ocupación</h3>
        <div className="grid grid-cols-[auto_1fr] gap-x-3 text-texto2">
          <span>Unidades</span>
          <NivelesSemaforo medida="unidades" rangos={rangosUnidades} />
          <span>Almacenes</span>
          <NivelesSemaforo medida="almacenes" rangos={rangosAlmacenes} />
        </div>
      </section>
      <Seccion titulo="Incidencias">
        <Simbolo forma="mantenimiento" texto="En mantenimiento" />
        <Simbolo forma="bloqueo" texto="Tramo bloqueado" />
        <Elemento icono={<IconoMapaSvg forma="averiaTipo2" tamano={18} />} texto="Averiadas en el almacén" />
        {ORDEN_AVERIAS.map((tipo) => (
          <div key={tipo} className="col-span-full">
            <Elemento
              icono={<IconoMapaSvg forma={AVERIAS[tipo].forma} tamano={28} />}
              texto={<><span className="text-texto">{AVERIAS[tipo].nombre}:</span> {reglaCortaAveria(tipo, averias)}</>}
            />
          </div>
        ))}
      </Seccion>
      <Seccion titulo="Pedidos y rutas">
        <Elemento icono={<Linea color={COLOR_TIPO.AUTO} />} texto="Ruta de un auto" />
        <Elemento icono={<Linea color={COLOR_TIPO.MOTO} />} texto="Ruta de una moto" />
        <Elemento icono={<Linea color={COLOR_TIPO.BICICLETA} />} texto="Ruta de una bicicleta" />
        <Elemento icono={<Punto clase="bg-ambar" />} texto="Pedido pendiente" />
        <Elemento icono={<Punto clase="bg-azul" />} texto="Pedido en ruta" />
        <Elemento icono={<Punto clase="bg-rojo" />} texto="Pedido fuera de plazo" />
        <Elemento icono={<Linea discontinua />} texto="Ruta estimada" />
        <Simbolo forma="destinoCliente" texto="Destino de una ruta" />
      </Seccion>
      <p className="text-texto2">Punteado sobre un bloqueo: tramo previsto que todavía no es transitable.</p>
    </div>
  );
}

function Seccion({ titulo, children }: { titulo: string; children: ReactNode }) {
  return (
    <section>
      <h3 className="mb-1 font-semibold text-texto">{titulo}</h3>
      <div className="grid grid-cols-2 gap-x-3 gap-y-0.5 @min-[460px]:grid-cols-3 @min-[700px]:grid-cols-4">{children}</div>
    </section>
  );
}

function Elemento({ icono, texto }: { icono: ReactNode; texto: ReactNode }) {
  return (
    <div className="flex items-center gap-1.5 text-texto2">
      <span className="flex h-[22px] w-[22px] shrink-0 items-center justify-center">{icono}</span>
      <span>{texto}</span>
    </div>
  );
}

function Simbolo({ forma, color, texto }: { forma: NombreForma; color?: string; texto: string }) {
  return <Elemento icono={<IconoMapaSvg forma={forma} color={color} tamano={26} />} texto={texto} />;
}

const Punto = ({ clase }: { clase: string }) => <span className={`h-2.5 w-2.5 rounded-full ${clase}`} />;

const Linea = ({ color = 'currentColor', discontinua = false }: { color?: string; discontinua?: boolean }) => (
  <svg width={22} height={10} aria-hidden="true">
    <line x1={1} y1={5} x2={21} y2={5} stroke={color} strokeWidth={2.4} strokeDasharray={discontinua ? '5 4' : undefined} />
  </svg>
);
