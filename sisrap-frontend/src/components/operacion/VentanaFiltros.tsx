import type { ReactNode } from 'react';
import type { useFiltrosOperacion } from '../../estado/filtros';
import { useRangosAlmacenes, useRangosSemaforo } from '../../estado/SemaforoVehiculos';
import { BotonesSemaforo, BotonesTipoUnidad } from '../panel/BotonesSemaforo';

/** Contenido de la ventana "Filtros" del mapa. Lo que se oculta aquí se oculta también en las listas. */
export function VentanaFiltros({ filtros, alternar, restablecer, activos }: ReturnType<typeof useFiltrosOperacion>) {
  const rangosUnidades = useRangosSemaforo();
  const rangosAlmacenes = useRangosAlmacenes();
  return (
    <div className="space-y-3">
      <Grupo titulo="Tipo de unidad">
        <BotonesTipoUnidad activos={filtros.tiposVehiculo} alternar={(t) => alternar('tiposVehiculo', t)} />
      </Grupo>
      <Grupo titulo="Carga de unidades">
        <BotonesSemaforo medida="unidades" rangos={rangosUnidades} activos={filtros.semaforoVehiculos} alternar={(n) => alternar('semaforoVehiculos', n)} />
      </Grupo>
      <Grupo titulo="Ocupación de almacenes">
        <BotonesSemaforo medida="almacenes" rangos={rangosAlmacenes} activos={filtros.semaforoAlmacenes} alternar={(n) => alternar('semaforoAlmacenes', n)} />
      </Grupo>
      <div className="flex items-center justify-between gap-3 border-t border-borde pt-2">
        <p className="text-[11px] leading-snug text-texto2">Valen para el mapa y para las listas del panel.</p>
        <button
          type="button"
          onClick={restablecer}
          disabled={activos === 0}
          className="shrink-0 rounded-md border border-borde px-2.5 py-1 font-medium text-texto enabled:hover:border-texto2 disabled:text-texto2/60"
        >
          Restablecer
        </button>
      </div>
    </div>
  );
}

function Grupo({ titulo, children }: { titulo: string; children: ReactNode }) {
  return (
    <div>
      <h3 className="mb-1.5 font-semibold text-texto">{titulo}</h3>
      {children}
    </div>
  );
}
