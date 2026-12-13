import { useRef } from 'react';
import type { RegistroEnMapa } from '../../hooks/useRegistroEnMapa';
import { useCerrarAlSalir } from '../../hooks/useCerrarAlSalir';
import { IconoRegistrar } from '../iconos';
import { Boton } from '../ui/Boton';
import { Aviso } from './AvisosOperacion';

/** Instrucciones mientras se elige en el mapa la ubicación de un pedido o el tramo de un bloqueo. */
export function AvisoCaptura({ registro }: { registro: RegistroEnMapa }) {
  const contenedor = useRef<HTMLDivElement | null>(null);
  useCerrarAlSalir(contenedor, true, registro.volverAlFormulario, false);

  const { puntos, trazadoListo } = registro;
  const boton = 'px-2.5 py-1 text-xs';

  if (registro.tipo === 'PEDIDO') {
    return (
      <div ref={contenedor}>
        <Aviso
          tono="info"
          icono={<IconoRegistrar tamano={18} />}
          titulo="Selecciona la ubicación del pedido"
          accion={<Boton variant="secundario" className={boton} onClick={registro.volverAlFormulario}>Cancelar</Boton>}
        >
          Haz clic en una intersección de la cuadrícula.
        </Aviso>
      </div>
    );
  }

  return (
    <div ref={contenedor}>
      <Aviso
        tono="info"
        icono={<IconoRegistrar tamano={18} />}
        titulo={`Selecciona los puntos del bloqueo (${puntos.length})`}
        pie={
          <div className="flex flex-wrap gap-2">
            <Boton
              variant="secundario"
              className={boton}
              onClick={registro.deshacerPunto}
              disabled={puntos.length === 0}
              disabledReason="Todavía no hay puntos."
            >
              Deshacer último punto
            </Boton>
            <Boton variant="secundario" className={boton} onClick={registro.volverAlFormulario}>Cancelar</Boton>
            <Boton
              className={boton}
              onClick={registro.volverAlFormulario}
              disabled={!trazadoListo}
              disabledReason="Faltan puntos o hay un tramo que no sigue una calle."
            >
              Finalizar puntos
            </Boton>
          </div>
        }
      >
        Haz clic en puntos consecutivos de una misma calle; puedes marcar varios tramos.{' '}
        <span className={puntos.length < 2 ? 'text-texto2' : trazadoListo ? 'text-mint' : 'text-rojo'}>
          {puntos.length < 2
            ? 'Selecciona al menos dos puntos para formar un tramo.'
            : trazadoListo
              ? 'Recorrido válido: todos los tramos siguen calles horizontales o verticales.'
              : 'Recorrido inválido: cada par de puntos consecutivos debe estar alineado. Deshaz el último punto para corregirlo.'}
        </span>
      </Aviso>
    </div>
  );
}
