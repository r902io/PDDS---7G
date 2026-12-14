import { useEffect, useState } from 'react';
import { conTransicion } from '../utilitarios/transicion';
import { leerVista, navegar as navegarOriginal, type Vista as VistaOriginal } from './navegacion';

export type Vista = VistaOriginal | { nombre: 'datos' };
export function navegar(vista: Vista) {
  if (vista.nombre === 'datos') window.location.hash = '#/datos';
  else navegarOriginal(vista);
}

const leer = (): Vista => /^#\/datos\/?$/.test(window.location.hash)
  ? { nombre: 'datos' } : leerVista(window.location.hash);

export function useVista(): Vista {
  const [vista, setVista] = useState<Vista>(leer);
  useEffect(() => {
    let enOperacion = leer().nombre === 'operacion';
    // La dirección se lee al aplicar el cambio: mientras se prepara la animación pudo llegar otro.
    const aplicar = () => setVista(leer());
    const actualizar = () => {
      const antes = enOperacion;
      enOperacion = leer().nombre === 'operacion';
      // Al entrar o salir de Operación, la cabecera se convierte en el botón "Menú" o al revés.
      if (antes !== enOperacion) conTransicion('navegacion', aplicar);
      else aplicar();
    };
    window.addEventListener('hashchange', actualizar);
    return () => window.removeEventListener('hashchange', actualizar);
  }, []);
  return vista;
}
