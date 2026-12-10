import { Component, Input, OnInit, booleanAttribute, numberAttribute } from '@angular/core';

export type FlowLogoVariant = 'mark' | 'horizontal' | 'stacked' | 'wide';
export type FlowLogoMotion = 'intro' | 'loop' | 'none';
export type FlowLogoTone = 'light' | 'dark';

let nextId = 0;

/**
 * Mixeway Flow brand mark: static orb + wave that grows from a soft blurred seed into the full mark.
 */
@Component({
  selector: 'app-flow-logo',
  standalone: true,
  templateUrl: './flow-logo.component.html',
  styleUrls: ['./flow-logo.component.scss'],
  host: {
    '(mouseenter)': 'replay()'
  }
})
export class FlowLogoComponent implements OnInit {
  @Input() variant: FlowLogoVariant = 'mark';
  @Input({ transform: numberAttribute }) size = 40;
  @Input() motion: FlowLogoMotion = 'intro';
  @Input() tone: FlowLogoTone = 'light';
  @Input({ transform: booleanAttribute }) glow = false;

  readonly uid = `flow-logo-${nextId++}`;
  settled = false;
  unfolding = false;
  private motionOk = true;

  ngOnInit(): void {
    if (typeof matchMedia !== 'undefined' && matchMedia('(prefers-reduced-motion: reduce)').matches) {
      this.motionOk = false;
      this.settled = true;
    } else if (this.motion === 'none') {
      this.settled = true;
    }
  }

  ref(name: string): string {
    const base = typeof location === 'undefined' ? '' : location.href.split('#')[0];
    return `url(${base}#${this.uid}-${name})`;
  }

  replay(): void {
    if (!this.motionOk || this.motion === 'none' || !this.settled || this.unfolding) {
      return;
    }
    this.unfolding = true;
  }

  onWaveAnimationEnd(event: AnimationEvent): void {
    const name = event.animationName || '';
    if (!name.includes('fl-unfold')) {
      return;
    }
    this.settled = true;
    this.unfolding = false;
  }
}
