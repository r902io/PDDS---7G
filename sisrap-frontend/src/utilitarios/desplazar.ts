/** Lleva un elemento al centro de su lista sin mover nada más de la página. */
export function desplazarEnLista(lista: HTMLElement | null, elemento: HTMLElement | null): void {
  if (!lista || !elemento) return;
  const desfase = elemento.getBoundingClientRect().top - lista.getBoundingClientRect().top;
  const top = lista.scrollTop + desfase - (lista.clientHeight - elemento.clientHeight) / 2;
  const reducir = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  lista.scrollTo({ top: Math.max(0, top), behavior: reducir ? 'auto' : 'smooth' });
}
