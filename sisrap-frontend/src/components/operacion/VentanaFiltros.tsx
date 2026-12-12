import type { FiltrosOperacion, SemaforoFiltro, TipoFlota } from '../../types/api';
import type { useFiltrosOperacion } from '../../estado/filtros';

const TIPOS: Array<{ id: TipoFlota; texto: string }> = [
  { id: 'AUTO', texto: 'Autos' },
  { id: 'MOTO', texto: 'Motos' },
  { id: 'BICICLETA', texto: 'Bicicletas' },
];
const CARGA: Array<{ id: SemaforoFiltro; texto: string; clase: string }> = [
  { id: 'VACIO', texto: 'Vacía', clase: 'text-texto2' },
  { id: 'VERDE', texto: 'Baja', clase: 'text-mint' },
  { id: 'AMARILLO', texto: 'Media', clase: 'text-ambar' },
  { id: 'ROJO', texto: 'Alta', clase: 'text-rojo' },
];

/** Contenido de la ventana "Filtros" del mapa. Lo que se oculta aquí se oculta también en las listas. */
export function VentanaFiltros({ filtros, alternar, restablecer, activos }: ReturnType<typeof useFiltrosOperacion>) {
  const boton = (activo: boolean, clase: string) =>
    `flex-1 rounded border px-2 py-1.5 text-xs font-semibold ${clase} ${activo ? 'border-current bg-panel2' : 'border-borde opacity-60'}`;
  return (
    <div className="space-y-3">
      <Grupo titulo="Tipo de unidad">
        {TIPOS.map(({ id, texto }) => (
          <button key={id} type="button" aria-pressed={filtros.tiposVehiculo.includes(id)} onClick={() => alternar('tiposVehiculo', id)}
            className={boton(filtros.tiposVehiculo.includes(id), 'text-texto')}>{texto}</button>
        ))}
      </Grupo>
      {(['semaforoVehiculos', 'semaforoAlmacenes'] as Array<Exclude<keyof FiltrosOperacion, 'tiposVehiculo'>>).map((campo) => (
        <Grupo key={campo} titulo={campo === 'semaforoVehiculos' ? 'Carga de unidades' : 'Ocupación de almacenes'}>
          {CARGA.map(({ id, texto, clase }) => (
            <button key={id} type="button" aria-pressed={filtros[campo].includes(id)} onClick={() => alternar(campo, id)}
              className={boton(filtros[campo].includes(id), clase)}>{texto}</button>
          ))}
        </Grupo>
      ))}
      <button type="button" onClick={restablecer} disabled={activos === 0} className="text-xs text-azul underline disabled:text-texto2 disabled:no-underline">
        Restablecer
      </button>
    </div>
  );
}

function Grupo({ titulo, children }: { titulo: string; children: React.ReactNode }) {
  return (
    <div>
      <h3 className="mb-1.5 text-xs font-semibold text-texto2">{titulo}</h3>
      <div className="flex gap-1.5">{children}</div>
    </div>
  );
}
