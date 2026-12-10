import { Component, Input, OnInit, booleanAttribute, numberAttribute } from '@angular/core';

export type FlowLogoVariant = 'mark' | 'horizontal' | 'stacked' | 'wide';
export type FlowLogoMotion = 'intro' | 'loop' | 'none';
export type FlowLogoTone = 'light' | 'dark';

let nextId = 0;

/**
 * Mixeway Flow brand mark: a gradient orb crossed by flowing waves, optionally with the wordmark.
 *
 * motion:
 *  - intro: the orb spins into place on load and spins once more on hover
 *  - loop:  as intro, then the colors keep slowly circling (showcase surfaces such as login)
 *  - none:  static
 */
@Component({
  selector: 'app-flow-logo',
  standalone: true,
  templateUrl: './flow-logo.component.html',
  styleUrls: ['./flow-logo.component.scss'],
  host: {
    '(mouseenter)': 'spin()'
  }
})
export class FlowLogoComponent implements OnInit {
  @Input() variant: FlowLogoVariant = 'mark';
  @Input({ transform: numberAttribute }) size = 40;
  @Input() motion: FlowLogoMotion = 'intro';
  @Input() tone: FlowLogoTone = 'light';
  @Input({ transform: booleanAttribute }) glow = false;

  readonly uid = `flow-logo-${nextId++}`;
  introDone = false;
  spinning = false;

  ngOnInit(): void {
    if (typeof matchMedia !== 'undefined' && matchMedia('(prefers-reduced-motion: reduce)').matches) {
      this.introDone = true;
    } else if (this.motion === 'none') {
      this.introDone = true;
    }
  }

  /**
   * SVG paint references are resolved against <base href>, which breaks gradients in Safari on
   * nested routes, so they are pinned to the current document URL instead of a bare fragment.
   */
  ref(name: string): string {
    const base = typeof location === 'undefined' ? '' : location.href.split('#')[0];
    return `url(${base}#${this.uid}-${name})`;
  }

  spin(): void {
    if ((this.motion === 'intro' || this.motion === 'loop') && this.introDone && !this.spinning) {
      this.spinning = true;
    }
  }

  onOrbAnimationEnd(event: AnimationEvent): void {
    const name = event.animationName || '';
    if (name.includes('fl-orb-intro')) {
      this.introDone = true;
    } else if (name.includes('fl-orb-spin') && !name.includes('fl-orb-intro')) {
      this.spinning = false;
    }
  }
}
