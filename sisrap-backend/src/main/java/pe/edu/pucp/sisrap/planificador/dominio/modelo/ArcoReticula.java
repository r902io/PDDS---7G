package pe.edu.pucp.sisrap.planificador.dominio.modelo;

import java.util.Set;
import java.util.HashSet;
import pe.edu.pucp.sisrap.geografia.dominio.Nodo;

public final class ArcoReticula {
    private ArcoReticula() { }

    /**
     * Índice compacto de bloqueos para las búsquedas de caminos.
     * Convierte las claves textuales "x,y" y "x1,y1|x2,y2" una sola vez,
     * evitando concatenar y calcular hashes de Strings para cada arco explorado.
     */
    public static final class IndiceBloqueos {
        private final Set<Integer> nodos;
        private final Set<Long> arcos;

        private IndiceBloqueos(Set<Integer> nodos, Set<Long> arcos) {
            this.nodos = nodos;
            this.arcos = arcos;
        }

        public boolean transitableComoExtremo(
                int x1, int y1, int x2, int y2,
                boolean origenDelTramo, boolean destinoDelTramo) {
            int primero = codigoNodo(x1, y1);
            int segundo = codigoNodo(x2, y2);
            if (arcos.contains(claveArcoCodificada(primero, segundo))) return false;
            if (nodos.contains(primero) && !origenDelTramo) return false;
            return !nodos.contains(segundo) || destinoDelTramo;
        }

        public boolean nodoBloqueado(int x, int y) {
            return nodos.contains(codigoNodo(x, y));
        }
    }

    private static final IndiceBloqueos SIN_BLOQUEOS =
            new IndiceBloqueos(Set.of(), Set.of());

    /** Compila un conjunto de bloqueos generado por BloqueosReticula. */
    public static IndiceBloqueos compilar(Set<String> bloqueos) {
        if (bloqueos == null || bloqueos.isEmpty()) return SIN_BLOQUEOS;

        Set<Integer> nodos = new HashSet<>();
        Set<Long> arcos = new HashSet<>();
        for (String entrada : bloqueos) {
            if (entrada == null || entrada.isBlank()) continue;
            int separador = entrada.indexOf('|');
            if (separador < 0) {
                nodos.add(parsearNodo(entrada));
            } else {
                int primero = parsearNodo(entrada.substring(0, separador));
                int segundo = parsearNodo(entrada.substring(separador + 1));
                arcos.add(claveArcoCodificada(primero, segundo));
            }
        }
        return new IndiceBloqueos(Set.copyOf(nodos), Set.copyOf(arcos));
    }

    private static int parsearNodo(String texto) {
        int coma = texto.indexOf(',');
        if (coma <= 0 || coma == texto.length() - 1) {
            throw new IllegalArgumentException("Clave de bloqueo inválida: " + texto);
        }
        int x = Integer.parseInt(texto.substring(0, coma));
        int y = Integer.parseInt(texto.substring(coma + 1));
        return codigoNodo(x, y);
    }

    // Las coordenadas de la retícula se almacenan en dos enteros de 16 bits.
    private static int codigoNodo(int x, int y) {
        if (x < Short.MIN_VALUE || x > Short.MAX_VALUE
                || y < Short.MIN_VALUE || y > Short.MAX_VALUE) {
            throw new IllegalArgumentException("Coordenada fuera del rango de la retícula: " + x + "," + y);
        }
        return (x << 16) | (y & 0xffff);
    }

    private static long claveArcoCodificada(int primero, int segundo) {
        int menor = Math.min(primero, segundo);
        int mayor = Math.max(primero, segundo);
        return ((long) menor << 32) | (mayor & 0xffffffffL);
    }

    public static String clave(int x1, int y1, int x2, int y2) {
        boolean primero = x1 < x2 || (x1 == x2 && y1 <= y2);
        return primero ? x1 + "," + y1 + "|" + x2 + "," + y2
                : x2 + "," + y2 + "|" + x1 + "," + y1;
    }

    public static boolean bloqueado(int x1, int y1, int x2, int y2, Set<String> bloqueos) {
        return bloqueos != null && (bloqueos.contains(clave(x1, y1, x2, y2))
                || bloqueos.contains(x2 + "," + y2)
                || bloqueos.contains(x1 + "," + y1));
    }

    /**
     * Un vértice de una poligonal de bloqueo puede ser el punto final de
     * una entrega o el punto desde el que se realiza el regreso, pero no un
     * nodo de tránsito. Ningún arco explícitamente cerrado se cruza.
     */
    public static boolean transitableComoExtremo(
            int x1, int y1, int x2, int y2, Set<String> bloqueos,
            boolean origenDelTramo, boolean destinoDelTramo) {
        if (bloqueos == null || bloqueos.isEmpty()) return true;
        if (bloqueos.contains(clave(x1, y1, x2, y2))) return false;
        if (bloqueos.contains(x1 + "," + y1) && !origenDelTramo) return false;
        if (bloqueos.contains(x2 + "," + y2) && !destinoDelTramo) return false;
        return true;
    }

    public static boolean caminoInterrumpido(Nodo origen, Iterable<Nodo> camino, Set<String> bloqueos) {
        Nodo previo = origen;
        for (Nodo siguiente : camino) {
            if (bloqueado(previo.getX(), previo.getY(), siguiente.getX(), siguiente.getY(), bloqueos)) {
                return true;
            }
            previo = siguiente;
        }
        return false;
    }
}
