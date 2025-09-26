import { useState } from 'react'
import reactLogo from './assets/react.svg'
import viteLogo from '/vite.svg'
import './App.css'
import RemoteRunner from './components/RemoteRunner'
import HybridRemoteRunner from './components/HybridRemoteRunner'

function App() {
  const [count, setCount] = useState(0)

  return (
    <>
        {/* <RemoteRunner></RemoteRunner> */}
        <HybridRemoteRunner></HybridRemoteRunner>
    </>
  )
}

export default App
