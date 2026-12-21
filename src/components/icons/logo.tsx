// MultiFace by Naimat: one face with two fading faces behind it, one
// profile becoming many. Drawn in currentColor so it follows the theme.
export const Logo = (props: React.SVGProps<SVGSVGElement>) => (
  <svg
    xmlns="http://www.w3.org/2000/svg"
    width={1200}
    height={1200}
    role="graphics-symbol img"
    fill="currentColor"
    viewBox="140 140 760 760"
    {...props}
  >
    <title>MultiFace by Naimat</title>
    <defs>
      <mask id="multiface-logo-face">
        <rect x="0" y="0" width="1024" height="1024" fill="#fff" />
        <rect x="494" y="494" width="46" height="96" rx="23" fill="#000" />
        <rect x="616" y="494" width="46" height="96" rx="23" fill="#000" />
        <path
          d="M486 664 Q578 742 670 664"
          fill="none"
          stroke="#000"
          strokeWidth={40}
          strokeLinecap="round"
        />
      </mask>
    </defs>
    <g mask="url(#multiface-logo-face)">
      <circle cx="392" cy="392" r="228" opacity={0.3} />
      <circle cx="482" cy="482" r="228" opacity={0.55} />
      <circle cx="578" cy="578" r="236" />
    </g>
  </svg>
);
