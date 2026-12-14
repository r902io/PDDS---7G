import { useRef, useState } from 'react';
import { navegar, type Vista } from '../../estado/NavegacionApp';
import { useCerrarAlSalir } from '../../hooks/useCerrarAlSalir';
import { IconoMenu } from '../iconos';

const DESTINOS: Array<{ texto: string; vista: Vista }> = [
  { texto: 'Escenarios', vista: { nombre: 'selector' } },
  { texto: 'Parámetros del escenario', vista: { nombre: 'datos' } },
  { texto: 'Resultados', vista: { nombre: 'resultado' } },
  { texto: 'Mantenimiento', vista: { nombre: 'mantenimiento', pestana: 'vehiculos' } },
];

/** Navegación de la vista de Operación, que no lleva cabecera para dejarle el alto al mapa. */
export function MenuOperacion() {
  const [abierto, setAbierto] = useState(false);
  const contenedor = useRef<HTMLDivElement | null>(null);
  useCerrarAlSalir(contenedor, abierto, () => setAbierto(false));

  return (
    <div ref={contenedor} className="relative">
      <button
        type="button"
        onClick={() => setAbierto((a) => !a)}
        aria-expanded={abierto}
        aria-controls="menu-operacion"
        className="inline-flex min-h-9 items-center gap-2 rounded-lg border border-borde bg-panel/90 px-3 text-sm font-medium text-texto shadow-lg hover:border-texto2 [view-transition-name:navegacion]"
      >
        <IconoMenu tamano={19} /> Menú
      </button>
      {abierto && (
        <nav
          id="menu-operacion"
          aria-label="Secciones"
          className="absolute left-0 top-full z-10 mt-1.5 w-60 rounded-lg border border-borde bg-panel p-1.5 shadow-2xl"
        >
          <button
            type="button"
            onClick={() => navegar({ nombre: 'selector' })}
            aria-label="SisRap, inicio"
            className="mb-1 block w-full rounded-md border-b border-borde px-3 py-2 text-left text-lg font-bold tracking-wide text-texto hover:bg-panel2"
          >
            Sis<span className="text-mint">Rap</span>
          </button>
          {DESTINOS.map(({ texto, vista }) => (
            <button
              key={texto}
              type="button"
              onClick={() => navegar(vista)}
              className="block min-h-9 w-full rounded-md px-3 py-2 text-left text-sm text-texto hover:bg-panel2"
            >
              {texto}
            </button>
          ))}
        </nav>
      )}
    </div>
  );
}
