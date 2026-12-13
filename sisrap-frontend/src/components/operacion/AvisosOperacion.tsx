import { useState, type ReactNode } from 'react';
import type { SnapshotSimulacion } from '../../types/api';
import { useSimulacion } from '../../estado/SimulacionContext';
import { navegar } from '../../estado/NavegacionApp';
import { hayCorrida, tipoResultado, type TipoResultado } from '../../utilitarios/escenarios';
import { formatoFechaHora, horaNavegador } from '../../utilitarios/formato';
import { Boton } from '../ui/Boton';
import { IconoAlerta, IconoCerrar, IconoColapso, IconoCorrecto, IconoDetener, IconoInfo, IconoPaquete, IconoReloj } from '../iconos';

type Tono = 'info' | 'exito' | 'aviso' | 'error' | 'neutro';

const TONOS: Record<Tono, { borde: string; texto: string }> = {
  info: { borde: 'border-azul/70', texto: 'text-azul' },
  exito: { borde: 'border-mint/70', texto: 'text-mint' },
  aviso: { borde: 'border-ambar/70', texto: 'text-ambar' },
  error: { borde: 'border-rojo/80', texto: 'text-rojo' },
  neutro: { borde: 'border-borde', texto: 'text-texto2' },
};

const RESULTADOS: Record<TipoResultado, { tono: Tono; icono: ReactNode; titulo: string; texto: string | null }> = {
  COLAPSO: {
    tono: 'error',
    icono: <IconoColapso tamano={18} />,
    titulo: 'Colapso logístico',
    texto: 'Un pedido no se entregó dentro de su plazo.',
  },
  COMPLETADA_CON_INCIDENCIAS: {
    tono: 'error',
    icono: <IconoColapso tamano={18} />,
    titulo: 'Corrida completada con incumplimientos',
    texto: 'El período terminó y al menos un pedido se entregó fuera de plazo.',
  },
  COMPLETADA: {
    tono: 'exito',
    icono: <IconoCorrecto tamano={18} />,
    titulo: 'Corrida completada',
    texto: 'El escenario llegó a su condición de término sin incumplimientos.',
  },
  ERROR: {
    tono: 'aviso',
    icono: <IconoAlerta tamano={18} />,
    titulo: 'Corrida detenida por un error o falta de datos',
    texto: null,
  },
  DETENIDA_MANUAL: {
    tono: 'neutro',
    icono: <IconoDetener tamano={16} />,
    titulo: 'Corrida detenida',
    texto: 'La detuvo la sesión que la controla.',
  },
};

/**
 * Avisos superpuestos al mapa. No ocupan filas: aparecer o cerrarse nunca
 * cambia el tamaño del mapa ni su escala.
 */
export function AvisosOperacion({
  snapshot,
  datosVigentes,
  recibidoEn,
  errorMapa,
  errorBloqueos,
  pedidoResaltado,
  conRuta,
  quitarResaltado,
  children,
}: {
  snapshot: SnapshotSimulacion;
  datosVigentes: boolean;
  recibidoEn: number | null;
  errorMapa: string | null;
  errorBloqueos: string | null;
  pedidoResaltado: number | null;
  /** El envío resaltado ya tiene una ruta que mostrar. */
  conRuta: boolean;
  quitarResaltado: () => void;
  /** Aviso de lo que se está haciendo en el mapa; va primero. */
  children?: ReactNode;
}) {
  const { aviso, cerrarAviso } = useSimulacion();
  const [cerrados, setCerrados] = useState<ReadonlySet<string>>(new Set());
  const cerrar = (clave: string) => () => setCerrados((previos) => new Set(previos).add(clave));

  const corrida = hayCorrida(snapshot);
  const tipo = tipoResultado(snapshot);
  const resultado = tipo ? RESULTADOS[tipo] : null;
  const claveResultado = `resultado-${snapshot.idSimulacion}-${tipo}`;
  const claveRefrigerio = `refrigerio-${snapshot.idSimulacion}-${snapshot.relojSimulado?.slice(0, 13)}`;
  const enRefrigerio = corrida && datosVigentes && snapshot.estado === 'EJECUTANDO' && snapshot.enRefrigerio === true;

  return (
    <div
      className="pointer-events-none absolute bottom-16 left-1/2 z-20 flex w-[min(560px,calc(100%-24px))] -translate-x-1/2 flex-col gap-2 @min-[980px]:bottom-auto @min-[980px]:top-3 @min-[980px]:w-[min(560px,calc(100%-660px))]"
    >
      {children}
      {corrida && !datosVigentes && (
        <Aviso tono="aviso" icono={<IconoAlerta tamano={18} />} titulo="Conexión en tiempo real perdida" urgente>
          Se muestra el último estado recibido a las <span className="font-mono">{horaNavegador(recibidoEn)}</span> (hora
          de este dispositivo). Reconectando automáticamente…
        </Aviso>
      )}

      {aviso && (
        <Aviso tono={aviso.tipo === 'error' ? 'error' : 'info'} icono={<IconoInfo tamano={18} />} alCerrar={cerrarAviso}>
          {aviso.texto}
        </Aviso>
      )}

      {pedidoResaltado != null && (
        <Aviso tono="exito" icono={<IconoPaquete tamano={18} />} alCerrar={quitarResaltado}>
          Envío <span className="font-mono">#{pedidoResaltado}</span>{' '}
          {conRuta ? 'resaltado en el mapa.' : 'sin ruta todavía: se resaltará cuando tenga una unidad.'}
        </Aviso>
      )}

      {resultado && !cerrados.has(claveResultado) && (
        <Aviso
          tono={resultado.tono}
          icono={resultado.icono}
          titulo={resultado.titulo}
          alCerrar={cerrar(claveResultado)}
          accion={
            <Boton variant="secundario" className="py-1 text-xs" onClick={() => navegar({ nombre: 'resultado' })}>
              Ver resultado
            </Boton>
          }
        >
          {resultado.texto ?? snapshot.mensaje ?? 'No se informó la causa.'} Reloj al terminar:{' '}
          <span className="font-mono">{formatoFechaHora(snapshot.relojSimulado)}</span>.
        </Aviso>
      )}

      {enRefrigerio && !cerrados.has(claveRefrigerio) && (
        <Aviso tono="aviso" icono={<IconoReloj tamano={18} />} titulo="Horario de refrigerio" alCerrar={cerrar(claveRefrigerio)}>
          Las unidades están en pausa y retoman sus recorridos al terminar el descanso.
        </Aviso>
      )}

      {!corrida && !cerrados.has('sin-corrida') && (
        <Aviso
          tono="neutro"
          icono={<IconoInfo tamano={18} />}
          alCerrar={cerrar('sin-corrida')}
          accion={
            <Boton variant="secundario" className="py-1 text-xs" onClick={() => navegar({ nombre: 'selector' })}>
              Elegir escenario
            </Boton>
          }
        >
          No hay una corrida en curso. El mapa muestra la ciudad y los almacenes.
        </Aviso>
      )}

      {errorMapa && !cerrados.has(errorMapa) && (
        <Aviso tono="aviso" icono={<IconoAlerta tamano={18} />} titulo="No se pudo cargar el mapa" alCerrar={cerrar(errorMapa)}>
          Se muestra por ahora la retícula de 70 × 50 km. {errorMapa}
        </Aviso>
      )}
      {errorBloqueos && !cerrados.has(errorBloqueos) && (
        <Aviso tono="aviso" icono={<IconoAlerta tamano={18} />} titulo="Bloqueos no disponibles" alCerrar={cerrar(errorBloqueos)}>
          {errorBloqueos}
        </Aviso>
      )}
    </div>
  );
}

export function Aviso({
  tono,
  icono,
  titulo,
  children,
  accion,
  pie,
  alCerrar,
  urgente = false,
}: {
  tono: Tono;
  icono: ReactNode;
  titulo?: string;
  children: ReactNode;
  /** Botón junto al texto. */
  accion?: ReactNode;
  /** Fila de botones debajo del texto. */
  pie?: ReactNode;
  alCerrar?: () => void;
  urgente?: boolean;
}) {
  const { borde, texto } = TONOS[tono];
  return (
    <div
      role={urgente ? 'alert' : 'status'}
      className={`pointer-events-auto flex items-start gap-2.5 rounded-lg border bg-panel/95 px-3 py-2 text-xs text-texto shadow-xl ${borde}`}
    >
      <span className={`mt-0.5 shrink-0 ${texto}`}>{icono}</span>
      <div className="min-w-0 flex-1">
        {titulo && <p className={`text-sm font-semibold ${texto}`}>{titulo}</p>}
        <p className="leading-relaxed">{children}</p>
        {pie && <div className="mt-1.5">{pie}</div>}
      </div>
      {accion && <div className="shrink-0 self-center">{accion}</div>}
      {alCerrar && (
        <button type="button" onClick={alCerrar} aria-label="Cerrar aviso" title="Cerrar aviso" className="shrink-0 text-texto2 hover:text-texto">
          <IconoCerrar tamano={15} />
        </button>
      )}
    </div>
  );
}
