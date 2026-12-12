import type { ReactNode } from 'react';
import { navegar, type Vista } from '../estado/NavegacionApp';

/** Cabecera de todas las vistas menos Operación, que usa el menú flotante. */
export function Cabecera({ vista }: { vista: Vista }) {
  return (
    <header className="shrink-0 bg-panel border-b border-borde text-texto">
      <div className="flex min-h-10 flex-wrap items-center gap-x-5 gap-y-1 px-3 sm:px-5 py-0.5">
        <button
          onClick={() => navegar({ nombre: 'selector' })}
          className="min-h-9 text-lg font-bold tracking-wide focus-visible:outline-2 focus-visible:outline-mint"
          aria-label="SisRap · Inicio"
        >
          Sis<span className="text-mint">Rap</span>
        </button>

        <nav className="flex min-w-0 flex-1 flex-wrap items-center gap-0.5" aria-label="Secciones">
          <BotonNav activo={vista.nombre === 'selector'} onClick={() => navegar({ nombre: 'selector' })}>Escenarios</BotonNav>
          <BotonNav activo={vista.nombre === 'datos'} onClick={() => navegar({ nombre: 'datos' })}>Parámetros del escenario</BotonNav>
          <BotonNav activo={false} onClick={() => navegar({ nombre: 'operacion' })}>Operación</BotonNav>
          <BotonNav activo={vista.nombre === 'resultado'} onClick={() => navegar({ nombre: 'resultado' })}>Resultados</BotonNav>
          <BotonNav activo={vista.nombre === 'mantenimiento'} onClick={() => navegar({ nombre: 'mantenimiento', pestana: 'vehiculos' })}>Mantenimiento</BotonNav>
        </nav>
      </div>
    </header>
  );
}

function BotonNav({ activo, onClick, children }: { activo: boolean; onClick: () => void; children: ReactNode }) {
  return (
    <button
      onClick={onClick}
      aria-current={activo ? 'page' : undefined}
      className={`min-h-8 rounded-md px-2.5 py-1.5 text-xs sm:text-[13px] font-medium transition-colors focus-visible:outline-2 focus-visible:outline-mint ${activo ? 'bg-mint/10 text-mint' : 'text-texto2 hover:bg-panel2 hover:text-texto'}`}
    >
      {children}
    </button>
  );
}
