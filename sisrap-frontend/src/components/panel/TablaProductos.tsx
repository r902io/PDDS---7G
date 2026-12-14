import type { PaginaEnvios, ProductoEnvio } from '../../types/api';
import { ETIQUETA_ASIGNACION } from '../../utilitarios/envios';
import { formatoCoordenada, formatoEntero, horaEnContexto } from '../../utilitarios/formato';
import { colorDeVehiculo } from '../../utilitarios/vehiculos';

/** Un paquete por fila. La página la arma el back-end; aquí solo se muestra. */
export function TablaProductos({ datos, fechaReloj, pedidoResaltado, alResaltar, alCambiarPagina }: {
  datos: PaginaEnvios;
  fechaReloj: string | null;
  pedidoResaltado: number | null;
  alResaltar: (idPedido: number | null) => void;
  alCambiarPagina: (pagina: number) => void;
}) {
  const paginas = Math.max(1, Math.ceil(datos.totalProductos / datos.tamanio));
  const { pagina } = datos;
  return (
    <>
      <div className="min-h-0 flex-1 overflow-y-auto overscroll-contain rounded-md border border-borde">
        {datos.totalProductos === 0 ? (
          <p className="px-2 py-3 text-center text-[11px] text-texto2">No hay productos que cumplan el filtro.</p>
        ) : (
          <table className="w-full border-collapse text-[11px]">
            <thead>
              <tr className="text-left text-[10px] text-texto2">
                {['Producto', 'Pedido', 'Unidad', 'Destino'].map((t) => (
                  <th key={t} className="sticky top-0 border-b border-borde bg-panel px-1.5 py-1 font-semibold">{t}</th>
                ))}
                <th className="sticky top-0 border-b border-borde bg-panel px-1.5 py-1 text-right font-semibold" title="Hora real si ya se entregó; si no, la estimada">Entrega</th>
              </tr>
            </thead>
            <tbody>
              {datos.productos.map((p) => {
                const resaltado = pedidoResaltado === p.idPedido;
                return (
                  <tr
                    key={p.idProducto}
                    onClick={() => alResaltar(resaltado ? null : p.idPedido)}
                    title={`${ETIQUETA_ASIGNACION[p.estado]}. ${resaltado ? 'Clic para quitar el resaltado.' : 'Clic para resaltar la ruta de su pedido.'}`}
                    className={`cursor-pointer border-b border-borde/50 font-mono text-texto last:border-b-0 hover:bg-panel ${resaltado ? 'bg-mint/15' : ''}`}
                  >
                    <td className="whitespace-nowrap px-1.5 py-1 font-semibold">{p.idProducto}</td>
                    <td className="whitespace-nowrap px-1.5 py-1 text-texto2">
                      <button type="button" aria-pressed={resaltado} aria-label={`Resaltar el pedido ${p.idPedido} en el mapa`}>#{p.idPedido}</button>
                    </td>
                    <td className="whitespace-nowrap px-1.5 py-1" style={p.idVehiculo ? { color: colorDeVehiculo(p.idVehiculo) } : undefined}>
                      {p.idVehiculo ?? <span className="font-sans italic text-texto2">Sin unidad</span>}
                    </td>
                    <td className="whitespace-nowrap px-1.5 py-1">{formatoCoordenada(p.destino.x, p.destino.y)}</td>
                    <td className="whitespace-nowrap px-1.5 py-1 text-right"><HoraEntrega p={p} fechaReloj={fechaReloj} /></td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        )}
      </div>
      {paginas > 1 && (
        <nav aria-label="Páginas de productos" className="flex shrink-0 items-center justify-between text-[11px] text-texto2">
          <BotonPagina disabled={pagina === 0} onClick={() => alCambiarPagina(pagina - 1)}>Anterior</BotonPagina>
          <span>Página {formatoEntero(pagina + 1)} de {formatoEntero(paginas)}</span>
          <BotonPagina disabled={pagina + 1 >= paginas} onClick={() => alCambiarPagina(pagina + 1)}>Siguiente</BotonPagina>
        </nav>
      )}
    </>
  );
}

function HoraEntrega({ p, fechaReloj }: { p: ProductoEnvio; fechaReloj: string | null }) {
  if (p.horaEntrega) return <span className="text-mint">{horaEnContexto(p.horaEntrega, fechaReloj)}</span>;
  if (p.estado === 'SIN_ASIGNAR') return <><span className="font-sans text-texto2">plazo </span>{horaEnContexto(p.fechaLimite, fechaReloj)}</>;
  if (!p.horaLlegada) return <span className="font-sans italic text-texto2">sin hora</span>;
  if (p.llegadaReal) return <><span className="font-sans text-texto2">llegó </span>{horaEnContexto(p.horaLlegada, fechaReloj)}</>;
  return <span className="italic text-ambar">{horaEnContexto(p.horaLlegada, fechaReloj)} <span className="font-sans">est.</span></span>;
}

function BotonPagina({ disabled, onClick, children }: { disabled: boolean; onClick: () => void; children: string }) {
  return (
    <button type="button" disabled={disabled} onClick={onClick} className="rounded border border-borde px-2 py-1 enabled:hover:text-texto disabled:opacity-40">
      {children}
    </button>
  );
}
