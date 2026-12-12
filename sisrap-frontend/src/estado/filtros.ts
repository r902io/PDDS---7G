import { useCallback, useState } from 'react';
import type { FiltrosOperacion } from '../types/api';

export const FILTROS_INICIALES: FiltrosOperacion = {
  tiposVehiculo: ['AUTO', 'MOTO', 'BICICLETA'],
  semaforoVehiculos: ['VACIO', 'VERDE', 'AMARILLO', 'ROJO'],
  semaforoAlmacenes: ['VACIO', 'VERDE', 'AMARILLO', 'ROJO'],
};

type Campo = keyof FiltrosOperacion;

/** Filtros globales de Operación: valen a la vez para el mapa y para las listas del panel. */
export function useFiltrosOperacion() {
  const [filtros, setFiltros] = useState<FiltrosOperacion>(FILTROS_INICIALES);

  const alternar = useCallback(<C extends Campo>(campo: C, valor: FiltrosOperacion[C][number]) => {
    setFiltros((previos) => {
      const actuales = previos[campo] as Array<typeof valor>;
      const nuevos = actuales.includes(valor) ? actuales.filter((v) => v !== valor) : [...actuales, valor];
      return { ...previos, [campo]: nuevos };
    });
  }, []);
  const restablecer = useCallback(() => setFiltros(FILTROS_INICIALES), []);

  // Un filtro está activo cuando oculta algo.
  const activos = (Object.keys(FILTROS_INICIALES) as Campo[])
    .filter((campo) => filtros[campo].length < FILTROS_INICIALES[campo].length).length;

  return { filtros, alternar, restablecer, activos };
}
