import { useState } from 'react';
import type { PuntoSimulacion } from '../types/api';
import type { TipoRegistro } from '../components/mapa/RegistrarEnMapaModal';
import { useSimulacion } from '../estado/SimulacionContext';
import { trazadoValido } from '../utilitarios/bloqueos';
import { corridaActiva } from '../utilitarios/escenarios';

interface Registro {
  tipo: TipoRegistro;
  etapa: 'CERRADO' | 'FORMULARIO' | 'CAPTURA';
  puntos: PuntoSimulacion[];
  /** Cambia en cada apertura: el formulario empieza limpio y con la hora simulada de ese momento. */
  apertura: number;
}

const SIN_PUNTOS: PuntoSimulacion[] = [];
const CERRADO: Registro = { tipo: 'PEDIDO', etapa: 'CERRADO', puntos: SIN_PUNTOS, apertura: 0 };

export type RegistroEnMapa = ReturnType<typeof useRegistroEnMapa>;

/**
 * Registro de pedidos y bloqueos sobre el mapa: el formulario se aparta
 * mientras se eligen los puntos y vuelve con ellos, sin perder lo escrito.
 */
export function useRegistroEnMapa(alCapturar: () => void) {
  const { snapshot, rol } = useSimulacion();
  const [registro, setRegistro] = useState<Registro>(CERRADO);
  const { tipo, etapa, puntos, apertura } = registro;

  const motivoBloqueo = !corridaActiva(snapshot)
    ? 'Se registra durante una corrida.'
    : rol !== 'CONTROLADOR'
      ? 'Solo puede registrar la sesión que controla la corrida.'
      : null;

  const cambiar = (cambio: Partial<Registro>) => setRegistro((r) => ({ ...r, ...cambio }));

  return {
    /** Por qué no se puede registrar ahora; null si se puede. */
    motivoBloqueo,
    tipo,
    apertura,
    puntos,
    /** Los puntos ya forman un bloqueo que se puede registrar. */
    trazadoListo: tipo === 'BLOQUEO' && trazadoValido(puntos),
    abierto: etapa === 'FORMULARIO',
    // Si la corrida termina a mitad de la captura, el mapa vuelve a su uso normal.
    capturando: etapa === 'CAPTURA' && motivoBloqueo == null,

    abrir: (nuevo: TipoRegistro) =>
      setRegistro((r) => ({ tipo: nuevo, etapa: 'FORMULARIO', puntos: SIN_PUNTOS, apertura: r.apertura + 1 })),
    cerrar: () => cambiar({ etapa: 'CERRADO', puntos: SIN_PUNTOS }),

    /** Aparta el formulario para elegir en el mapa. Un bloqueo se vuelve a trazar desde el principio. */
    capturar: () => {
      alCapturar();
      setRegistro((r) => ({ ...r, etapa: 'CAPTURA', puntos: r.tipo === 'BLOQUEO' ? SIN_PUNTOS : r.puntos }));
    },
    elegirPunto: (punto: PuntoSimulacion) => setRegistro((r) => {
      if (r.tipo === 'PEDIDO') return { ...r, etapa: 'FORMULARIO', puntos: [punto] };
      const ultimo = r.puntos[r.puntos.length - 1];
      return ultimo?.x === punto.x && ultimo?.y === punto.y ? r : { ...r, puntos: [...r.puntos, punto] };
    }),
    deshacerPunto: () => setRegistro((r) => ({ ...r, puntos: r.puntos.slice(0, -1) })),
    limpiarPuntos: () => cambiar({ puntos: SIN_PUNTOS }),
    volverAlFormulario: () => cambiar({ etapa: 'FORMULARIO' }),
  };
}
