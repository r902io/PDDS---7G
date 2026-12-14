/** Lo seleccionado no está entre las filas de la lista: lo dice y ofrece mostrarlo. */
export function AvisoOculto({ nombre, motivo, mostrar }: { nombre: string; motivo: string; mostrar: () => void }) {
  return (
    <div role="status" className="flex shrink-0 items-center justify-between gap-2 rounded-md border border-ambar/60 bg-ambar/10 px-2 py-1.5 text-[11px] text-texto">
      <span>Selección: <span className="font-semibold">{nombre}</span>, {motivo}.</span>
      <button type="button" onClick={mostrar} className="shrink-0 rounded border border-borde bg-panel px-2 py-1 font-semibold hover:border-texto2">
        Mostrar
      </button>
    </div>
  );
}
