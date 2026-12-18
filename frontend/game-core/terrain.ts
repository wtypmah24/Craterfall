import { MapPreset, WORLD_HEIGHT, WORLD_WIDTH } from '../game-shared/types';

export const CELL_AIR = 0;
export const CELL_TOPSOIL = 1;
export const CELL_ROCK = 2;
export const CELL_BEDROCK = 3;

export class DestructibleTerrain {
  public readonly width = WORLD_WIDTH;
  public readonly height = WORLD_HEIGHT;
  public readonly cells: Uint8Array;

  constructor(cells?: Uint8Array) {
    if (cells && cells.length === this.width * this.height) {
      this.cells = new Uint8Array(cells);
    } else {
      this.cells = new Uint8Array(this.width * this.height);
    }
  }

  public static generate(preset: MapPreset, seed = Date.now()): DestructibleTerrain {
    const terrain = new DestructibleTerrain();
    terrain.generatePreset(preset, seed);
    return terrain;
  }

  private mulberry32(a: number): () => number {
    return () => {
      let t = (a += 0x6d2b79f5);
      t = Math.imul(t ^ (t >>> 15), t | 1);
      t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
      return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
    };
  }

  public generatePreset(preset: MapPreset, seed: number): void {
    const rand = this.mulberry32(seed);
    const p1 = rand() * Math.PI * 2;
    const p2 = rand() * Math.PI * 2;
    const p3 = rand() * Math.PI * 2;

    this.cells.fill(CELL_AIR);

    for (let x = 0; x < this.width; x++) {
      const nx = x / this.width; // 0..1
      let surfaceY = 220;

      if (preset === 'ALPINE_RIDGE') {
        const ridge = Math.sin(nx * Math.PI) * -75;
        const hills =
          Math.sin(nx * 7 + p1) * 26 +
          Math.sin(nx * 15 + p2) * 12 +
          Math.cos(nx * 29 + p3) * 5;
        surfaceY = 245 + ridge + hills;
      } else if (preset === 'CANYON_ARCH') {
        const canyon = Math.pow(Math.abs(nx - 0.5) * 2, 1.8) * -95;
        const noise = Math.sin(nx * 10 + p1) * 18 + Math.cos(nx * 22 + p2) * 7;
        surfaceY = 268 + canyon + noise;
      } else if (preset === 'TWIN_PEAKS') {
        const peakLeft = Math.exp(-Math.pow((nx - 0.28) / 0.14, 2)) * -105;
        const peakRight = Math.exp(-Math.pow((nx - 0.72) / 0.14, 2)) * -105;
        const noise = Math.sin(nx * 12 + p1) * 14 + Math.cos(nx * 26 + p2) * 6;
        surfaceY = 258 + peakLeft + peakRight + noise;
      } else if (preset === 'SUNKEN_FORTRESS') {
        const walls =
          nx > 0.18 && nx < 0.24
            ? -58
            : nx > 0.76 && nx < 0.82
              ? -58
              : nx > 0.44 && nx < 0.56
                ? -44
                : 0;
        const base = Math.sin(nx * 8 + p1) * 12 + Math.cos(nx * 20 + p3) * 4;
        surfaceY = 248 + walls + base;
      }

      const clampedTop = Math.max(70, Math.min(this.height - 28, Math.round(surfaceY)));

      for (let y = clampedTop; y < this.height; y++) {
        if (y >= this.height - 8) {
          this.cells[y * this.width + x] = CELL_BEDROCK;
        } else if (y < clampedTop + 4) {
          this.cells[y * this.width + x] = CELL_TOPSOIL;
        } else {
          this.cells[y * this.width + x] = CELL_ROCK;
        }
      }
    }

    // Add a natural arch bridge in CANYON_ARCH
    if (preset === 'CANYON_ARCH') {
      const centerX = Math.floor(this.width * 0.5);
      for (let x = centerX - 65; x <= centerX + 65; x++) {
        const dx = (x - centerX) / 65;
        const archTop = Math.round(168 + dx * dx * 32);
        const archThickness = Math.round(16 - dx * dx * 4);
        for (let y = archTop; y < archTop + archThickness; y++) {
          if (y >= 0 && y < this.height - 8) {
            this.cells[y * this.width + x] = y < archTop + 3 ? CELL_TOPSOIL : CELL_ROCK;
          }
        }
      }
    }
  }

  public getCell(x: number, y: number): number {
    const ix = Math.floor(x);
    const iy = Math.floor(y);
    if (ix < 0 || ix >= this.width) return CELL_AIR;
    if (iy < 0) return CELL_AIR;
    if (iy >= this.height) return CELL_BEDROCK;
    return this.cells[iy * this.width + ix];
  }

  public isSolid(x: number, y: number): boolean {
    return this.getCell(x, y) !== CELL_AIR;
  }

  public carveCrater(cx: number, cy: number, radius: number): number {
    const r = Math.max(1, Math.round(radius));
    const rSq = r * r;
    const minX = Math.max(0, Math.floor(cx - r));
    const maxX = Math.min(this.width - 1, Math.ceil(cx + r));
    const minY = Math.max(0, Math.floor(cy - r));
    const maxY = Math.min(this.height - 9, Math.ceil(cy + r)); // protect bedrock

    let destroyed = 0;
    for (let y = minY; y <= maxY; y++) {
      const dy = y - cy;
      for (let x = minX; x <= maxX; x++) {
        const dx = x - cx;
        if (dx * dx + dy * dy <= rSq) {
          const idx = y * this.width + x;
          if (this.cells[idx] !== CELL_AIR && this.cells[idx] !== CELL_BEDROCK) {
            this.cells[idx] = CELL_AIR;
            destroyed++;
          }
        }
      }
    }

    // Re-tint newly exposed top cells lightly? Keep rock exposed as raw crater!
    return destroyed;
  }

  public findSurfaceY(x: number, startY = 0): number {
    const ix = Math.max(0, Math.min(this.width - 1, Math.floor(x)));
    const sy = Math.max(0, Math.floor(startY));
    for (let y = sy; y < this.height; y++) {
      if (this.cells[y * this.width + ix] !== CELL_AIR) {
        return y;
      }
    }
    return this.height - 8;
  }

  /**
   * Compact 16-bit RLE encoding: each run is uint16 = (count << 2) | (material & 3), max count 16383.
   */
  public encodeRLE(): string {
    const runs: number[] = [];
    const len = this.cells.length;
    let i = 0;
    while (i < len) {
      const val = this.cells[i] & 3;
      let count = 1;
      while (i + count < len && (this.cells[i + count] & 3) === val && count < 16383) {
        count++;
      }
      runs.push((count << 2) | val);
      i += count;
    }

    const bytes = new Uint8Array(runs.length * 2);
    for (let r = 0; r < runs.length; r++) {
      bytes[r * 2] = runs[r] & 0xff;
      bytes[r * 2 + 1] = (runs[r] >> 8) & 0xff;
    }

    // Base64 encode compatible with both Node and Browser
    let binary = '';
    const chunkSize = 8192;
    for (let offset = 0; offset < bytes.length; offset += chunkSize) {
      const slice = bytes.subarray(offset, offset + chunkSize);
      binary += String.fromCharCode(...slice);
    }
    return btoa(binary);
  }

  public static decodeRLE(base64: string): DestructibleTerrain {
    const binary = atob(base64);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) {
      bytes[i] = binary.charCodeAt(i);
    }

    const terrain = new DestructibleTerrain();
    let writeIdx = 0;
    for (let i = 0; i + 1 < bytes.length; i += 2) {
      const packed = bytes[i] | (bytes[i + 1] << 8);
      const val = packed & 3;
      const count = packed >>> 2;
      const end = Math.min(terrain.cells.length, writeIdx + count);
      terrain.cells.fill(val, writeIdx, end);
      writeIdx = end;
    }
    return terrain;
  }
}
