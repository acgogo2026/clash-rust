import { SvgIcon, type SvgIconProps } from '@mui/material'

const paths = {
  home: 'M3 10.5 12 3l9 7.5M5 9v12h5v-7h4v7h5V9',
  proxy: 'M2 8.5a16 16 0 0 1 20 0M5 12a11 11 0 0 1 14 0M8.5 15.5a5.5 5.5 0 0 1 7 0M12 19h.01',
  profile: 'M5 3h11l4 4v14H5zM15 3v5h5M9 12h7M9 16h5',
  connection: 'M10 14a5 5 0 0 0 7 0l3-3a5 5 0 0 0-7-7l-2 2M14 10a5 5 0 0 0-7 0l-3 3a5 5 0 0 0 7 7l2-2',
  settings: 'M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8M10 2h4l.6 3 2 .8L19 4l3 3-1.8 2.4.8 2 3 .6v4l-3 .6-.8 2L22 21l-3 3-2.4-1.8-2 .8-.6 3h-4l-.6-3-2-.8L5 24l-3-3 1.8-2.4-.8-2L0 16v-4l3-.6.8-2L2 7l3-3 2.4 1.8 2-.8z',
  log: 'M5 4h14M5 9h14M5 14h14M5 19h9',
  power: 'M12 2v10M6.3 5.6a9 9 0 1 0 11.4 0',
  shield: 'M12 2 3 6v6c0 5 9 10 9 10s9-5 9-10V6zM8 12l3 3 5-6',
  down: 'M12 3v17M5 13l7 7 7-7',
  up: 'M12 21V4M5 11l7-7 7 7',
  chevron: 'm9 5 7 7-7 7',
  expand: 'm6 9 6 6 6-6',
  add: 'M12 5v14M5 12h14',
  check: 'm5 12 4 4L19 6',
  close: 'm6 6 12 12M6 18 18 6',
  refresh: 'M20 7v5h-5M4 17v-5h5M5.1 8a8 8 0 0 1 13.3-3l1.6 2M4 17l1.6 2a8 8 0 0 0 13.3-3',
  speed: 'M4 18a9 9 0 1 1 16 0M12 12l4-5M11 15h2',
  delete: 'M3 6h18M9 6V3h6v3M5 6l1 15h12l1-15M10 10v7M14 10v7',
  search: 'M10 3a7 7 0 1 0 0 14 7 7 0 0 0 0-14M15 15l6 6',
  upload: 'M12 16V3M7 8l5-5 5 5M4 15v6h16v-6',
  moon: 'M20.5 14A9 9 0 0 1 10 3a9 9 0 1 0 10.5 11z',
  sun: 'M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8M12 1v3M12 20v3M1 12h3M20 12h3M4 4l2 2M18 18l2 2M4 20l2-2M18 6l2-2',
  globe: 'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0M3 12h18M12 3c5 5 5 13 0 18-5-5-5-13 0-18',
  clock: 'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0M12 6v6l4 2',
  info: 'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0M12 11v6M12 7h.01',
  more: 'M5 12h.01M12 12h.01M19 12h.01',
} as const

export type IconName = keyof typeof paths

export function Icon({ name, ...props }: SvgIconProps & { name: IconName }) {
  return <SvgIcon {...props} viewBox={name === 'settings' ? '-2 0 28 28' : '0 0 24 24'}>
    <path d={paths[name]} fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" />
  </SvgIcon>
}
