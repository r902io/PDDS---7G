import type { ReactNode } from 'react';
import type { SemaforoFiltro, TipoFlota } from '../../types/api';
import { COLOR_SEMAFORO, describirNivel, NOMBRE_NIVEL, ORDEN_NIVELES, rangoNivel, type Medida, type RangosSemaforo } from '../../utilitarios/semaforo';
import { COLOR_TIPO, ETIQUETA_TIPO_PLURAL, ORDEN_TIPOS } from '../../utilitarios/vehiculos';
import type { NombreForma } from '../iconos/formas';
import { IconoMapaSvg } from '../iconos';

const FORMA_TIPO: Record<TipoFlota, NombreForma> = { AUTO: 'auto', MOTO: 'moto', BICICLETA: 'bicicleta' };

/**
 * Niveles del semáforo como texto de su color. Es el mismo control en el mapa,
 * en las listas y en la leyenda, para que un nivel se lea siempre igual.
 */
export function BotonesSemaforo({ medida, rangos, activos, alternar }: {
  medida: Medida;
  rangos: RangosSemaforo;
  activos: SemaforoFiltro[];
  alternar: (nivel: SemaforoFiltro) => void;
}) {
  return (
    <div className="flex gap-1.5" role="group" aria-label={medida === 'unidades' ? 'Carga de unidades' : 'Ocupación de almacenes'}>
      {ORDEN_NIVELES.map((nivel) => (
        <Alternable
          key={nivel}
          activo={activos.includes(nivel)}
          color={COLOR_SEMAFORO[nivel]}
          titulo={describirNivel(medida, nivel, rangos)}
          alPulsar={() => alternar(nivel)}
        >
          {NOMBRE_NIVEL[medida][nivel]}
        </Alternable>
      ))}
    </div>
  );
}

/** Tipos de unidad con el mismo icono que llevan en el mapa. */
export function BotonesTipoUnidad({ activos, alternar }: { activos: TipoFlota[]; alternar: (tipo: TipoFlota) => void }) {
  return (
    <div className="flex gap-1.5" role="group" aria-label="Tipo de unidad">
      {ORDEN_TIPOS.map((tipo) => {
        const activo = activos.includes(tipo);
        return (
          <Alternable
            key={tipo}
            activo={activo}
            color={COLOR_TIPO[tipo]}
            titulo={`${activo ? 'Ocultar' : 'Mostrar'} ${ETIQUETA_TIPO_PLURAL[tipo].toLowerCase()}`}
            alPulsar={() => alternar(tipo)}
          >
            <IconoMapaSvg forma={FORMA_TIPO[tipo]} color={COLOR_TIPO[tipo]} tamano={20} />
            {ETIQUETA_TIPO_PLURAL[tipo]}
          </Alternable>
        );
      })}
    </div>
  );
}

/** Niveles con su rango en una línea, sin acción: para la leyenda. */
export function NivelesSemaforo({ medida, rangos }: { medida: Medida; rangos: RangosSemaforo }) {
  return (
    <ul className="flex flex-wrap gap-x-3">
      {ORDEN_NIVELES.map((nivel) => (
        <li key={nivel} style={{ color: COLOR_SEMAFORO[nivel] }}>
          <span className="font-semibold">{NOMBRE_NIVEL[medida][nivel]}</span>
          {nivel !== 'VACIO' && ` ${rangoNivel(nivel, rangos)}`}
        </li>
      ))}
    </ul>
  );
}

function Alternable({ activo, color, titulo, alPulsar, children }: {
  activo: boolean;
  color: string;
  titulo: string;
  alPulsar: () => void;
  children: ReactNode;
}) {
  return (
    <button
      type="button"
      onClick={alPulsar}
      aria-pressed={activo}
      title={titulo}
      className={`inline-flex min-h-8 flex-1 items-center justify-center gap-1 rounded-md border px-1.5 text-xs transition-colors ${
        activo ? 'font-bold' : 'border-borde font-medium opacity-55 hover:opacity-90'
      }`}
      style={activo ? { color, borderColor: color, backgroundColor: `${color}1f` } : { color }}
    >
      {children}
    </button>
  );
}
