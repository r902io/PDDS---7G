/**
 * Lleva la hora simulada que se ve en el mapa hasta los relojes de la pantalla.
 *
 * El mapa dibuja varias veces por segundo y con un pequeño retraso respecto del
 * servidor. Este canal evita volver a renderizar React en cada cuadro y hace que
 * los relojes marquen el mismo instante que las posiciones de las unidades.
 */
export interface CanalReloj {
  /** Última hora dibujada, "AAAA-MM-DDTHH:MM"; null si el mapa todavía no dibujó. */
  actual: string | null;
  emitir: (iso: string) => void;
  suscribir: (oyente: (iso: string) => void) => () => void;
}

export function crearCanalReloj(): CanalReloj {
  const oyentes = new Set<(iso: string) => void>();
  const canal: CanalReloj = {
    actual: null,
    emitir(iso) {
      const minuto = iso.slice(0, 16);
      if (minuto === canal.actual) return;
      canal.actual = minuto;
      for (const oyente of oyentes) oyente(minuto);
    },
    suscribir(oyente) {
      oyentes.add(oyente);
      return () => { oyentes.delete(oyente); };
    },
  };
  return canal;
}
